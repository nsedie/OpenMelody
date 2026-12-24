package dev.openmelody.protocol

/** [COMMUNITY-BASELINE-064414] OPOv1 captured literals. The extra HELLO trailer
 * is outside LEN. Never derive arbitrary commands from a Lab edit. */
object OpoV1 {
    const val TOKEN = "B550A069"
    const val HELLO_SEQ = 0x23
    fun hello() = bytes(0xAA, 7, 0, 0, 0, 1, HELLO_SEQ, 0, 0, 0x12)
    fun register(token: String = TOKEN): ByteArray {
        require(token.matches(Regex("[0-9a-fA-F]{8}"))) { "Expected four hex bytes" }
        return bytes(0xAA, 12, 0, 0, 0, 0x85, 0x41, 5, 0, 0) +
            token.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
    fun query() = bytes(0xAA, 9, 0, 0, 4, 0x82, 0x44, 2, 0, 0, 0xF2)
    fun anc(mode: Anc, seq: Int = 0x42): ByteArray =
        Framer.encode(Packet(Command.SET_ANC.id, seq, AncCodec.set(mode, brief = true))).single()
}

/** [COMMUNITY-BASELINE-064414] Two conflicting mode tables, see PROTOCOL_NOTES.md.
 * Mask in the current-mode report can point to a child, not the submitted parent. */
object AncCodec {
    fun set(mode: Anc, brief: Boolean) = bytes(1, 1, when (mode) {
        Anc.OFF -> if (brief) 4 else 1
        Anc.ANC -> if (brief) 1 else 2
        Anc.TRANSPARENCY -> if (brief) 2 else 4
        Anc.MAX -> 16
        Anc.MODERATE -> 32
        Anc.LIGHT -> 64
        Anc.SMART -> 128
    })

    fun report(data: ByteArray, brief: Boolean): Anc? {
        if (data.size !in 3..6 || data.u(0) != 1 || data.u(1) != 1) return null
        val value = (2 until data.size).fold(0) { v, i -> v or (data.u(i) shl (8 * (i - 2))) }
        return when (value) {
            1 -> if (brief) Anc.ANC else Anc.OFF
            2 -> if (brief) Anc.TRANSPARENCY else Anc.ANC
            4 -> if (brief) Anc.OFF else Anc.TRANSPARENCY
            8 -> Anc.OFF
            16 -> Anc.MAX
            32 -> Anc.MODERATE
            64 -> Anc.LIGHT
            128 -> Anc.SMART
            256 -> Anc.TRANSPARENCY
            else -> null
        }
    }
}

/** [COMMUNITY-BASELINE-064414] Feature ids from the 064414 status query and §16. */
object Switches {
    const val WEAR = 4
    const val GAME = 6
    const val GOLDEN = 11
    const val DUAL = 17
    const val SPATIAL = 27
    const val BASS = 29
    fun query() = bytes(7, 5, WEAR, GOLDEN, DUAL, GAME, SPATIAL, BASS)
}

/** [COMMUNITY-BASELINE-064414] QuickBuds §§6,13,17,19. Functions reject truncated records. */
object Reports {
    private val frequencies = listOf(62, 250, 1000, 4000, 8000, 16000)
    val presets = mapOf(3 to "Balanced", 4 to "Clear vocals", 5 to "Bass")

    fun isNord(payload: ByteArray) = payload.size >= 4 && payload.u(0) == 0 &&
        payload.u(1) == 0x14 && payload.u(2) == 0x44 && payload.u(3) == 6

    fun firmware(data: ByteArray): String? {
        if (data.isEmpty()) return null
        val fields = data.copyOfRange(1, data.size).decodeToString().split(',')
        if (fields.size != 3 * data.u(0)) return null
        return fields.chunked(3).filter { it[1] == "2" && it[2].matches(Regex("[0-9]{1,6}")) }
            .joinToString(".") { it[2] }.ifEmpty { null }
    }

    fun pairs(data: ByteArray): Map<Int, Int> {
        if (data.isEmpty() || data.size != 1 + data.u(0) * 2) return emptyMap()
        val pairs = (1 until data.size step 2).associate { data.u(it) to data.u(it + 1) }
        return if (pairs.size == data.u(0)) pairs else emptyMap()
    }

    fun wear(bits: Int) = when {
        bits !in 0..15 -> Wear.UNKNOWN
        bits and 2 != 0 -> Wear.IN_EAR
        bits and 1 != 0 -> Wear.OUT
        else -> Wear.IN_CASE
    }

    data class Custom(val id: Int, val selected: Boolean, val name: String, val gains: List<Int>)

    fun custom(data: ByteArray): List<Custom>? {
        if (data.isEmpty() || data.u(0) > 3) return null
        var p = 1
        val entries = mutableListOf<Custom>()
        repeat(data.u(0)) {
            if (p + 5 >= data.size || data[p + 1].toInt() != -6 || data.u(p + 2) != 6) return null
            val selected = data.u(p) == 1
            val id = data.u(p + 3)
            val size = data.u(p + 4)
            p += 5
            if (p + size + 19 > data.size) return null
            val name = data.copyOfRange(p, p + size).decodeToString()
            p += size
            if (data.u(p++) != frequencies.size) return null
            val gains = frequencies.map { frequency ->
                if (data.u(p) + data.u(p + 1) * 256 != frequency) return null
                p += 3
                data[p - 1].toInt().takeIf { it in -6..6 } ?: return null
            }
            entries.add(Custom(id, selected, name, gains))
        }
        return entries.takeIf { p == data.size && it.distinctBy { item -> item.id }.size == it.size }
    }

    const val PROFILE = "OpenMelody"

    /** Only creates or saves the named OpenMelody preset. No delete path. */
    fun saveEq(gains: List<Int>, existing: List<Custom>): ByteArray {
        require(gains.size == frequencies.size && gains.all { it in -6..6 })
        val slot = existing.singleOrNull { it.name == PROFILE }
        require(slot != null || (existing.size < 3 && existing.none { it.name == PROFILE }))
        val name = PROFILE.encodeToByteArray()
        var body = bytes(if (slot == null) 1 else 2, -6, 6, slot?.id ?: 0, name.size) + name + bytes(gains.size)
        frequencies.forEachIndexed { i, hz -> body += bytes(hz, hz ushr 8, gains[i]) }
        return body
    }

    data class PeerInfo(val name: String, val connected: Boolean, val current: Boolean)

    fun peers(data: ByteArray): List<PeerInfo>? {
        if (data.isEmpty()) return null
        var p = 1
        val result = mutableListOf<PeerInfo>()
        repeat(data.u(0)) { i ->
            p += 6 // Discard address
            if (p + 4 > data.size) return null
            val len = data.u(p)
            if (len != 3 + data.u(p + 3) || p + 1 + len > data.size) return null
            val name = data.copyOfRange(p + 4, p + 1 + len).decodeToString().filter { !it.isISOControl() }
            result.add(PeerInfo(name.ifEmpty { "Device " + (i + 1) }, data.u(p + 1) == 2, data.u(p + 2) and 1 != 0))
            p += len + 1
        }
        return result.takeIf { p == data.size }
    }
}
