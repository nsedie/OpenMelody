package dev.openmelody.protocol

import java.io.ByteArrayOutputStream
import java.util.UUID

fun ByteArray.u(i: Int): Int = this[i].toInt() and 255
fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
fun ByteArray.hex() = joinToString(" ") { (it.toInt() and 255).toString(16).padStart(2, '0').uppercase() }

/** [COMMUNITY-BASELINE-064414] All transport UUIDs here. CCCD is the standard GATT descriptor. */
object Services {
    val PRIMARY: UUID = UUID.fromString("0000079A-D102-11E1-9B23-00025B00A5A5")
    val ALTERNATE: UUID = UUID.fromString("00001107-D102-11E1-9B23-00025B00A5A5")
    val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    val WRITE: UUID = UUID.fromString("0100079A-D102-11E1-9B23-00025B00A5A5")
    val NOTIFY: UUID = UUID.fromString("0200079A-D102-11E1-9B23-00025B00A5A5")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")
    const val CHANNEL = 15
    fun classicOrder(advertised: Set<UUID>?): List<UUID> = buildList {
        add(PRIMARY)
        add(ALTERNATE)
        if (advertised != null && advertised.none { it == PRIMARY || it == ALTERNATE }) add(SPP)
    }
}

/** [COMMUNITY-BASELINE-064414] Closed send list. Bit positions from QuickBuds §5.
 * Excludes all OTA, debug, reset, restart, codec, bootloader and unpair operations. */
enum class Command(val id: Int, val bit: Int? = null) {
    HELLO(0x0100), PRODUCT(0x0103), FIRMWARE(0x0105, 0), BATTERY(0x0106),
    GESTURES(0x0108, 3), WEAR(0x0109, 4), ANC(0x010C, 8), SWITCHES(0x010D),
    PRESET(0x010F, 10), PEERS(0x0112, 29), CUSTOM(0x0122, 34), BASS(0x0124, 38),
    PROMPT(0x0130, 57), OFFER(0x0200), SUBSCRIBE_ONE(0x0201), SUBSCRIBE(0x0205, 22),
    FIND(0x0400, 5), WRITE_GESTURES(0x0401, 3), SET_SWITCH(0x0403, 7), SET_ANC(0x0404, 8),
    FIT(0x0405, 9), SET_PRESET(0x0406, 10), SAVE_CUSTOM(0x0418, 34), SET_BASS(0x041B, 38),
    SET_PROMPT(0x0427, 57);

    val reply get() = id or 0x8000
    fun supported(bitmap: ByteArray): Boolean {
        val n = bit ?: return true
        return n / 8 < bitmap.size && (bitmap.u(n / 8) and (1 shl (n % 8))) != 0
    }
}

/** [COMMUNITY-BASELINE-064414] Incoming events and the sole time response (§11). */
object Events {
    const val PUSH = 0x0204
    const val TIME = 0x0500
    const val SWITCHES = 0x0503
    const val PRESET = 0x0504
    const val CUSTOM = 0x0506
    const val BASS = 0x0508
    const val BATTERY_ID = 1
    const val WEAR_ID = 2
    const val ANC_ID = 3
    const val FIT_ID = 4
    const val GAME_ID = 5
    const val PEERS_ID = 6
    const val GESTURE_ID = 0xF1

    fun answerTime(request: Packet, seconds: Long): Packet {
        require(request.command == TIME)
        return Packet(TIME or 0x8000, request.seq, bytes(0) + ByteArray(4) { (seconds ushr (8 * it)).toByte() })
    }
}

/** [COMMUNITY-BASELINE-064414] Inner envelope, usable for either bearer. */
data class Packet(val command: Int, val seq: Int, val data: ByteArray = byteArrayOf()) {
    init { require(command in 0..65535 && seq in 0..255 && data.size <= 65535) }

    val ok get() = data.firstOrNull() == 0.toByte()
    fun encode() = bytes(command, command ushr 8, seq, data.size, data.size ushr 8) + data

    companion object {
        fun parse(raw: ByteArray): Packet {
            require(raw.size >= 5)
            val len = raw.u(3) + (raw.u(4) shl 8)
            require(raw.size == len + 5)
            return Packet(raw.u(0) + (raw.u(1) shl 8), raw.u(2), raw.copyOfRange(5, raw.size))
        }
    }
}

/** [COMMUNITY-BASELINE-064414] Unsigned base-128 LSB-first frame lengths. */
object Varint {
    fun encode(value: Int): ByteArray {
        require(value >= 0)
        var n = value
        val result = ByteArrayOutputStream()
        do {
            val v = n and 127
            n = n ushr 7
            result.write(if (n == 0) v else v or 128)
        } while (n != 0)
        return result.toByteArray()
    }

    fun decode(input: ByteArray, offset: Int = 0): Pair<Int, Int> {
        var n = 0
        for (i in 0..4) {
            require(offset + i in input.indices)
            val octet = input.u(offset + i)
            require(i < 4 || octet <= 7)
            n = n or ((octet and 127) shl (7 * i))
            if (octet < 128) {
                require(i == 0 || octet != 0)
                return n to (i + 1)
            }
        }
        error("Unreachable")
    }
}

/** [COMMUNITY-BASELINE-064414] Bounded stream parser. Recreate on every connection. */
class Framer {
    private var pending = byteArrayOf()
    private var fragments: ByteArrayOutputStream? = null
    private var expected = 0

    fun feed(bytes: ByteArray): List<Packet> = buildList {
        val data = pending + bytes
        var i = 0
        while (i < data.size) {
            if (data.u(i) != SOF) { i++; continue }
            if (i + 1 == data.size) break
            val wide = data.u(i + 1) >= 128
            if (wide && i + 2 == data.size) break
            if (wide && data.u(i + 2) !in 1..127) { i++; continue }
            val (length, count) = Varint.decode(data, i + 1)
            if (length !in 4..MAX_INBOUND) { i++; continue }
            val start = i + 1 + count
            val end = start + length
            if (end > data.size) break
            if (data.u(start + 1) != 0) { i++; continue }
            val slice = data.u(start) and 3
            if (slice == 0) {
                fragments = null
                parseOrNull(data.copyOfRange(start + 2, end))?.let { add(it) }
            } else {
                val fsn = data.u(start + 2)
                if (slice == 1) {
                    fragments = ByteArrayOutputStream()
                    expected = 0
                }
                val partial = fragments
                if (partial == null || fsn != expected || partial.size() + length - 3 > 65540) {
                    fragments = null
                } else {
                    partial.write(data, start + 3, length - 3)
                    expected = (expected + 1) and 255
                    if (slice == 3) {
                        parseOrNull(partial.toByteArray())?.let { add(it) }
                        fragments = null
                    }
                }
            }
            i = end
        }
        pending = data.copyOfRange(i, data.size)
    }

    private fun parseOrNull(raw: ByteArray): Packet? = try {
        Packet.parse(raw)
    } catch (_: IllegalArgumentException) { null }

    companion object {
        private const val SOF = 0xAA
        private const val MAX_INBOUND = 4096
        fun encode(packet: Packet, mtu: Int = 660): List<ByteArray> {
            require(mtu in 9..660)
            fun frame(data: ByteArray) = bytes(SOF) + Varint.encode(data.size) + data
            val body = packet.encode()
            if (body.size + 3 + Varint.encode(body.size + 2).size <= mtu) {
                return listOf(frame(bytes(0, 0) + body))
            }
            val capacity = mtu - if (mtu <= 129) 5 else 6
            return buildList {
                var i = 0
                while (i < body.size) {
                    val end = (i + capacity).coerceAtMost(body.size)
                    val flag = when { i == 0 -> 1; end == body.size -> 3; else -> 2 }
                    add(frame(bytes(flag, 0, size) + body.copyOfRange(i, end)))
                    i = end
                }
            }
        }
    }
}
