package dev.openmelody.protocol

/** [COMMUNITY-BASELINE-064414] QuickBuds OPPO protocol §§15,21 and model catalog.
 * Slot 06 is a candidate until an actual main-button row reports it. */
enum class Side(val device: Int) { LEFT(1), RIGHT(2) }
enum class Slot(val act: Int) { SINGLE(1), DOUBLE(2), TRIPLE(3), HOLD(4), LONG_HOLD(6) }
enum class Action(val fn: Int) {
    NONE(0), PLAY_PAUSE(1), PREVIOUS(5), NEXT(6), ANC_CYCLE(8), VOLUME_UP(11),
    VOLUME_DOWN(12), GAME_MODE(17), VOICE_ASSISTANT(3)
}

data class Key(val side: Side, val slot: Slot)

enum class Wear { IN_EAR, OUT, IN_CASE, UNKNOWN }
enum class Anc { OFF, ANC, TRANSPARENCY, LIGHT, MODERATE, MAX, SMART }

data class GestureRow(val device: Int, val button: Int, val act: Int, val fn: Int) {
    init { require(listOf(device, button, act, fn).all { it in 0..255 }) }

    val key: Key?
        get() {
            if (button != 1) return null // [COMMUNITY-BASELINE-064414] never edit call rows
            val side = Side.entries.find { it.device == device } ?: return null
            val slot = Slot.entries.find { it.act == act } ?: return null
            return Key(side, slot)
        }
    val action get() = Action.entries.find { it.fn == fn }
    fun bytes() = bytes(device, button, act, fn)

    companion object {
        fun of(key: Key, action: Action) = GestureRow(key.side.device, 1, key.slot.act, action.fn)
    }
}

/** Preserve unfamiliar rows and reject ambiguous updates. Input includes read status. */
class GestureTable private constructor(val rows: List<GestureRow>) {
    private val unique = rows.groupBy { it.key }.mapValues { it.value.singleOrNull() }
    val mappings: Map<Key, Action> = buildMap {
        unique.forEach { (k, row) -> if (k != null) row?.action?.let { put(k, it) } }
    }
    val unknown: List<String> = rows.filter { it.key !in mappings }.map { it.bytes().hex() }

    fun withChange(key: Key, action: Action): GestureTable {
        require(key in mappings) { "Slot absent, ambiguous or unrecognized. Read controls again." }
        return GestureTable(rows.map { if (it.key == key) it.copy(fn = action.fn) else it })
    }

    fun writeBody(): ByteArray {
        val body = ByteArray(1 + rows.size * 4)
        body[0] = rows.size.toByte()
        rows.forEachIndexed { index, row -> row.bytes().copyInto(body, 1 + index * 4) }
        return body
    }

    companion object {
        fun decode(payload: ByteArray): GestureTable {
            require(payload.size >= 2 && payload.u(0) == 0) { "Gesture read refused" }
            val count = payload.u(1)
            require(count > 0 && payload.size == 2 + count * 4) { "Incomplete gesture table" }
            return GestureTable(List(count) { i ->
                val start = i * 4 + 2
                GestureRow(payload.u(start), payload.u(start + 1), payload.u(start + 2), payload.u(start + 3))
            })
        }
        fun fromMappings(mappings: Map<Key, Action>): GestureTable {
            require(mappings.isNotEmpty())
            return GestureTable(mappings.map { (key, action) -> GestureRow.of(key, action) })
        }
    }
}
