package dev.openmelody.dsp

import java.util.Locale
import kotlin.math.pow
import org.json.JSONArray
import org.json.JSONObject

/**
 * The importer parses data only. It never follows Include paths or executes other APO commands.
 * GraphicEQ grid from https://pittvandewitt.github.io/Wavelet/Import/.
 */
object ProfileFiles {
    const val limit = 128 * 1024
    private const val number = """([-+]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?)"""
    private val preamp = Regex("""Preamp\s*:\s*$number\s*dB""", RegexOption.IGNORE_CASE)
    private val filter = Regex(
        """Filter\s*\d*\s*:\s*ON\s+(PK|LSC|HSC)\s+Fc\s+$number\s*Hz\s+Gain\s+$number\s*dB\s+Q\s+$number""",
        RegexOption.IGNORE_CASE,
    )
    private val disabled = Regex("""Filter\s*\d*\s*:\s*OFF\b.*""", RegexOption.IGNORE_CASE)
    private val pair = Regex("""$number\s+$number""")

    fun parse(content: String, name: String = "Imported EQ"): Profile {
        require(content.length <= limit) { "Choose a text profile under 128 KB" }
        var level: Double? = null
        val filters = mutableListOf<Filter>()
        val points = mutableListOf<Point>()
        content.removePrefix("\uFEFF").lineSequence().forEachIndexed { i, raw ->
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty() || disabled.matches(line)) return@forEachIndexed
            val pre = preamp.matchEntire(line)
            val f = filter.matchEntire(line)
            when {
                pre != null -> {
                    require(level == null) { "Repeated preamp" }
                    level = pre.groupValues[1].toDouble()
                }
                f != null -> {
                    val (kind, hz, db, q) = f.destructured
                    filters += Filter(Kind.valueOf(kind.uppercase()), hz.toDouble(), db.toDouble(), q.toDouble())
                }
                line.startsWith("GraphicEQ:", ignoreCase = true) -> {
                    require(points.isEmpty()) { "Repeated GraphicEQ" }
                    line.substringAfter(':').trim().trimEnd(';').split(';').forEach { token ->
                        val (hz, db) = requireNotNull(pair.matchEntire(token.trim())) {
                            "Expected a frequency and gain on line " + (i + 1)
                        }.destructured
                        points += Point(hz.toDouble(), db.toDouble())
                    }
                }
                else -> throw IllegalArgumentException("Unsupported EQ instruction on line " + (i + 1))
            }
        }
        require(filters.isNotEmpty() || points.isNotEmpty() || level != null) { "No EQ data found" }
        return Profile(name.trim().take(72).ifBlank { "Imported EQ" }, level ?: 0.0, filters, points)
    }

    fun apo(profile: Profile): String = buildString {
        if (profile == Profile.elite) {
            appendLine("# A-Audio Elite (bass mode) · AutoEq / Innerfidelity via OPRA")
            appendLine("# CC BY-SA 4.0 · https://creativecommons.org/licenses/by-sa/4.0/")
        }
        appendLine("Preamp: " + profile.preamp + " dB")
        profile.filters.forEachIndexed { index, f ->
            appendLine("Filter " + (index + 1) + ": ON " + f.kind + " Fc " + f.hz +
                " Hz Gain " + f.db + " dB Q " + f.q)
        }
        if (profile.points.isNotEmpty()) {
            appendLine(profile.points.joinToString("; ", prefix = "GraphicEQ: ") { it.hz.toString() + " " + it.db })
        }
    }

    /** Fold the profile preamp into the gains because Wavelet imports one GraphicEQ line. */
    fun graphic(profile: Profile): String = (0..126).joinToString("; ", prefix = "GraphicEQ: ") {
        val hz = (20 * 1.0563.pow(it)).toInt()
        val db = profile.gain(hz.toDouble()) + profile.preamp
        "%d %.4f".format(Locale.US, hz, db)
    }
}

internal object SettingsJson {
    fun encode(s: DspSettings): String = JSONObject().apply {
        put("version", 1)
        put("enabled", s.enabled)
        put("global", s.global)
        put("name", s.profile.name)
        put("apo", ProfileFiles.apo(s.profile))
        put("bass", s.bass.toDouble())
        put("treble", s.treble.toDouble())
        put("autoHeadroom", s.autoHeadroom)
        put("ceiling", s.ceiling.toDouble())
        put("balance", s.balance.toDouble())
        put("night", s.night)
        put("spatial", s.spatial)
        put("correction", s.correction.enabled)
        put("left", JSONArray(s.correction.left))
        put("right", JSONArray(s.correction.right))
    }.toString()

    fun decode(text: String): DspSettings {
        require(text.length <= ProfileFiles.limit * 2)
        val json = JSONObject(text)
        require(json.getInt("version") == 1)
        fun ear(field: String): List<Float> {
            val values = json.getJSONArray(field)
            require(values.length() == 6)
            return List(6) { values.getDouble(it).toFloat() }
        }
        return DspSettings(
            enabled = json.getBoolean("enabled"),
            global = json.getBoolean("global"),
            profile = ProfileFiles.parse(json.getString("apo"), json.getString("name")),
            bass = json.getDouble("bass").toFloat(),
            treble = json.getDouble("treble").toFloat(),
            autoHeadroom = json.getBoolean("autoHeadroom"),
            ceiling = json.getDouble("ceiling").toFloat(),
            balance = json.getDouble("balance").toFloat(),
            night = json.getBoolean("night"),
            spatial = json.getBoolean("spatial"),
            correction = if (json.has("correction")) {
                EarCorrection(json.getBoolean("correction"), ear("left"), ear("right"))
            } else EarCorrection(),
        )
    }
}
