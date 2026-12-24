package dev.openmelody.dsp

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class Kind { PK, LSC, HSC }

/** Q parameterization of the W3C Audio EQ Cookbook, including both shelf types.
 * https://www.w3.org/TR/audio-eq-cookbook/
 */
data class Filter(val kind: Kind, val hz: Double, val db: Double, val q: Double) {
    init {
        require(hz in 1.0..23_999.0 && db in -36.0..36.0 && q in 0.05..50.0) {
            "Filter frequency, gain or Q is out of range"
        }
    }

    internal fun biquad(): Biquad {
        val w = radians(hz)
        val a = 10.0.pow(db / 40)
        val alpha = sin(w) / (2 * q)
        val c = cos(w)
        val p = a + 1
        val m = a - 1
        val k = 2 * sqrt(a) * alpha
        return when (kind) {
            Kind.PK -> Biquad(
                1 + alpha * a, -2 * c, 1 - alpha * a,
                1 + alpha / a, -2 * c, 1 - alpha / a,
            )
            Kind.LSC -> Biquad(
                a * (p - m * c + k), 2 * a * (m - p * c), a * (p - m * c - k),
                p + m * c + k, -2 * (m + p * c), p + m * c - k,
            )
            Kind.HSC -> Biquad(
                a * (p + m * c + k), -2 * a * (m + p * c), a * (p + m * c - k),
                p - m * c + k, 2 * (m - p * c), p - m * c - k,
            )
        }
    }
}

private fun radians(hz: Double) = 2 * PI * hz / 48_000

internal class Biquad(
    private val b0: Double, private val b1: Double, private val b2: Double,
    private val a0: Double, private val a1: Double, private val a2: Double,
) {
    // Multiply numerator and denominator by e^jw before taking squared magnitudes.
    fun db(c: Double, s: Double): Double {
        fun power(x: Double, y: Double, z: Double): Double {
            val real = (x + z) * c + y
            val imaginary = (x - z) * s
            return real * real + imaginary * imaginary
        }
        return 10 * log10(power(b0, b1, b2) / power(a0, a1, a2))
    }
}

data class Point(val hz: Double, val db: Double) {
    init {
        require(hz in 1.0..23_999.0 && db in -96.0..36.0) { "Graphic EQ point out of range" }
    }
}

data class Profile(
    val name: String,
    val preamp: Double,
    val filters: List<Filter> = emptyList(),
    val points: List<Point> = emptyList(),
) {
    init {
        require(preamp in -60.0..12.0) { "Preamp must be between −60 and +12 dB" }
        require(filters.size <= 64 && points.size <= 4096) { "Too many EQ bands" }
        require(points.zipWithNext().all { it.first.hz < it.second.hz }) {
            "Graphic EQ frequencies must increase"
        }
    }

    private val biquads = filters.map(Filter::biquad)

    /** Combined magnitude of all filters in dB before preamp. */
    fun gain(hz: Double): Double {
        val w = radians(hz)
        val c = cos(w)
        val s = sin(w)
        return biquads.sumOf { it.db(c, s) } + interpolate(points, hz)
    }

    companion object {
        // User-supplied AutoEq / Innerfidelity via OPRA, CC BY-SA 4.0.
        val elite = Profile(
            "A-Audio Elite (bass mode)",
            -6.4,
            listOf(
                Filter(Kind.LSC, 105.0, 0.7, 0.70),
                Filter(Kind.PK, 7923.0, 6.7, 1.11),
                Filter(Kind.PK, 1020.0, -7.3, 1.01),
                Filter(Kind.PK, 2217.0, 7.3, 1.58),
                Filter(Kind.PK, 197.0, -3.0, 1.34),
                Filter(Kind.HSC, 10000.0, 5.4, 0.70),
                Filter(Kind.PK, 56.0, 0.6, 1.82),
                Filter(Kind.PK, 4421.0, -1.8, 3.17),
                Filter(Kind.PK, 8313.0, -2.7, 3.12),
                Filter(Kind.PK, 5793.0, 1.8, 4.29),
            ),
        )
    }
}

private fun interpolate(points: List<Point>, hz: Double): Double {
    if (points.isEmpty()) return 0.0
    if (hz <= points.first().hz) return points.first().db
    if (hz >= points.last().hz) return points.last().db
    val i = points.binarySearchBy(hz) { it.hz }
    if (i >= 0) return points[i].db
    val a = points[-i - 2]
    val b = points[-i - 1]
    return a.db + (b.db - a.db) * ln(hz / a.hz) / ln(b.hz / a.hz)
}

fun frequencyAt(position: Float): Double = 20 * 1000.0.pow(position.toDouble())

/** Personal, phone-only, per-ear correction in dB. */
data class EarCorrection(
    val enabled: Boolean = false,
    val left: List<Float> = List(6) { 0f },
    val right: List<Float> = List(6) { 0f },
) {
    init {
        require(left.size == 6 && right.size == 6 && (left + right).all { it in -6f..6f })
    }

    private fun points(gains: List<Float>) =
        centers.mapIndexed { i, hz -> Point(hz.toDouble(), gains[i].toDouble()) }

    private val leftPoints = points(left)
    private val rightPoints = points(right)

    fun offset(hz: Double, forLeft: Boolean): Double =
        if (enabled) interpolate(if (forLeft) leftPoints else rightPoints, hz) else 0.0

    companion object {
        val centers = listOf(250, 500, 1000, 2000, 4000, 8000)
    }
}

data class DspSettings(
    val enabled: Boolean = true,
    val global: Boolean = false,
    val profile: Profile = Profile.elite,
    val bass: Float = 0f,
    val treble: Float = 0f,
    val autoHeadroom: Boolean = true,
    val ceiling: Float = -1f,
    val balance: Float = 0f,
    val night: Boolean = false,
    val spatial: Boolean = false,
    val correction: EarCorrection = EarCorrection(),
) {
    init {
        require(bass in -6f..12f && treble in -6f..12f)
        require(ceiling in -6f..-0.5f && balance in -1f..1f)
    }

    fun toJson(): String = SettingsJson.encode(this)

    companion object {
        fun fromJson(text: String): DspSettings = SettingsJson.decode(text)
    }
}

/** Model response and Android band approximation. The hardware can quantize the band edges. */
class Response(private val settings: DspSettings) {
    private val profile = settings.profile
    private val trims = listOf(
        Filter(Kind.LSC, 105.0, settings.bass.toDouble(), 0.707),
        Filter(Kind.HSC, 8000.0, settings.treble.toDouble(), 0.707),
    ).filter { it.db != 0.0 }
    private val shape = profile.copy(filters = trims, points = emptyList())

    fun gain(hz: Double, left: Boolean? = null) = profile.gain(hz) + shape.gain(hz) +
        if (left == null) 0.0 else settings.correction.offset(hz, left)

    private fun peakAt(hz: Double) = gain(hz) +
        max(settings.correction.offset(hz, true), settings.correction.offset(hz, false))

    // Include exact point and centre frequencies to catch narrow peaks between samples.
    val preamp by lazy {
        if (!settings.autoHeadroom) profile.preamp else {
            var peak = (0..1024).maxOf { peakAt(frequencyAt(it / 1024f)) }
            profile.filters.forEach { peak = max(peak, peakAt(it.hz)) }
            profile.points.forEach { peak = max(peak, peakAt(it.hz)) }
            if (settings.correction.enabled) {
                EarCorrection.centers.forEach { peak = max(peak, peakAt(it.toDouble())) }
            }
            min(profile.preamp, -ceil(peak.coerceAtLeast(0.0) * 10) / 10)
        }
    }

    fun inputDb(left: Boolean): Float {
        val attenuate = (if (left) settings.balance else -settings.balance).coerceAtLeast(0f)
        return (preamp + 20 * log10((1f - attenuate).coerceAtLeast(0.0001f).toDouble())).toFloat()
    }

    fun bands(count: Int, left: Boolean = true): List<Point> {
        require(count in 2..127)
        return List(count) { i ->
            val center = frequencyAt(i.toFloat() / (count - 1))
            val edge = if (i == count - 1) 20_000.0 else frequencyAt((i + 0.5f) / (count - 1))
            Point(edge, gain(center, left).coerceIn(-60.0, 24.0))
        }
    }

    /** Smooth over a half-octave on each side of each nominal hardware center. */
    fun mirror(): List<Float> = mirrorCenters.map { center ->
        (-4..4).map { gain(center * 2.0.pow(it / 8.0)) }.average().coerceIn(-6.0, 6.0).toFloat()
    }

    companion object {
        val mirrorCenters = listOf(62, 250, 1000, 4000, 8000, 16000)
    }
}
