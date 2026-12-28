package dev.openmelody.transport

import dev.openmelody.protocol.*

internal fun BudsState.batteries(data: ByteArray, time: Long = System.currentTimeMillis()): BudsState {
    val values = Reports.pairs(data)
    if (values.keys.any { it !in 1..3 }) return this
    fun Bud.apply(part: Int): Bud {
        val raw = values[part] ?: return this
        val level = raw and 127
        // The closed-lid zero sentinel belongs to the case, not the individual buds.
        if (level > 100 || (part == 3 && level == 0)) return this
        return copy(battery = level, charging = raw and 128 != 0)
    }
    val updated = case.apply(3)
    return copy(left = left.apply(1), right = right.apply(2), case = updated,
        caseSeen = if (updated !== case) time else caseSeen)
}

internal fun BudsState.wearing(data: ByteArray): BudsState {
    val values = Reports.pairs(data)
    if (values.keys.any { it !in 1..3 }) return this
    fun Bud.apply(part: Int) = values[part]?.let { copy(wear = Reports.wear(it)) } ?: this
    return copy(left = left.apply(1), right = right.apply(2))
}

internal fun BudsState.push(data: ByteArray, brief: Boolean = false): BudsState {
    if (data.size < 2) return this
    val body = data.copyOfRange(1, data.size)
    return when (data.u(0)) {
        Events.ANC_ID -> AncCodec.report(body, brief)?.let { copy(anc = it) } ?: this
        Events.WEAR_ID -> wearing(body)
        Events.BATTERY_ID -> batteries(body)
        Events.GAME_ID -> if (body.u(0) in 0..1 && game != (body.u(0) == 1))
            copy(game = body.u(0) == 1, priorGame = game, lastGameChange = System.nanoTime()) else this
        Events.PEERS_ID -> paired(body)
        Events.FIT_ID -> {
            if (body.size !in listOf(2, 4)) return this
            val results = Reports.pairs(bytes(body.size / 2) + body)
            fun label(side: Side) = when (results[side.device]) {
                1 -> "good"
                0 -> "average"
                6 -> "poor"
                else -> "unknown"
            }
            copy(fit = "Left " + label(Side.LEFT) + " · Right " + label(Side.RIGHT), testingFit = false)
        }
        else -> this
    }
}

internal fun BudsState.paired(data: ByteArray): BudsState {
    val peers = Reports.peers(data) ?: return this
    return copy(peers = peers.map { Peer(it.name, it.connected, it.current) })
}

internal fun GestureTable.asState(previous: BudsState) = previous.copy(mappings = mappings, unknownSlots = unknown)
