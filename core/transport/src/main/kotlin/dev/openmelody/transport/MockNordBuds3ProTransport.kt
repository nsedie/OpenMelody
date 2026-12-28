package dev.openmelody.transport

import dev.openmelody.protocol.*
import kotlinx.coroutines.flow.*

/** Simulation only. All writes stay local and survive disconnect on this instance. */
class MockNordBuds3ProTransport : BudsTransport {
    val factoryMappings: Map<Key, Action> = buildMap {
        for (side in Side.entries) {
            put(Key(side, Slot.SINGLE), Action.NONE)
            put(Key(side, Slot.DOUBLE), Action.NEXT)
            put(Key(side, Slot.TRIPLE), Action.PREVIOUS)
            put(Key(side, Slot.HOLD), Action.ANC_CYCLE)
            put(Key(side, Slot.LONG_HOLD), Action.NONE)
        }
    }
    private var table = GestureTable.fromMappings(factoryMappings)
    private val current = MutableStateFlow(BudsState(
        mode = Mode.MOCK, deviceId = "mock-064414", firmware = "064414 · simulation",
        left = Bud(85, false, Wear.IN_EAR), right = Bud(90, false, Wear.IN_EAR),
        case = Bud(64, true), caseSeen = System.currentTimeMillis(), mappings = table.mappings,
        anc = Anc.SMART, ancModes = Anc.entries.toSet(), game = false, wearDetection = true,
        dual = true, bass = 2, bassRange = -8..5, eq = List(6) { 0 }, canEq = true,
        presets = Reports.presets, preset = Reports.presets.keys.first(), spatial = false, prompt = 4,
        canFind = true, canFit = true, canManagePeers = true, goldenSound = false,
        gestureEventsOffered = true,
        peers = listOf(Peer("This phone", true, true), Peer("Laptop", true), Peer("Tablet", false))
    ))
    private val trace = Trace()
    private val events = MutableSharedFlow<Key>(extraBufferCapacity = 16)
    override val state = current.asStateFlow()
    override val log = trace.lines.asStateFlow()
    override val gestures = events.asSharedFlow()

    @Volatile var rejectHold = false
    private var sequence = 0

    private fun exchange(command: Command, payload: ByteArray = bytes(), reply: ByteArray = bytes(0)) {
        sequence = sequence % 190 + 1
        trace.record(true, Packet(command.id, sequence, payload))
        trace.record(false, Packet(command.reply, sequence, reply))
    }

    private fun change(update: (BudsState) -> BudsState): Boolean {
        if (!state.value.connected) return false
        current.update(update)
        return true
    }

    override suspend fun connect() {
        current.update { it.copy(connected = true, message = "Simulated 064414") }
        trace.note("Mock · no Bluetooth traffic")
        exchange(Command.PRODUCT, reply = bytes(0, 0x14, 0x44, 6)) // [COMMUNITY-BASELINE-064414]
        exchange(Command.OFFER, reply = bytes(0, 2, Events.WEAR_ID, Events.BATTERY_ID))
        trace.record(true, Packet(Command.SUBSCRIBE.id, ++sequence, bytes(2, Events.WEAR_ID, Events.BATTERY_ID)))
        refresh()
    }

    override suspend fun disconnect() {
        current.update { it.copy(connected = false, message = "Disconnected", ringing = false) }
    }

    override suspend fun refresh() {
        if (state.value.connected) readGestures()
    }

    override suspend fun readGestures(): Map<Key, Action> {
        check(state.value.connected) { "Mock disconnected" }
        val reply = bytes(0) + table.writeBody()
        exchange(Command.GESTURES, reply = reply)
        val observed = GestureTable.decode(reply)
        current.update { observed.asState(it) }
        return observed.mappings
    }

    override suspend fun writeGesture(key: Key, action: Action): Boolean {
        if (!state.value.connected) return false
        val attempt = table.withChange(key, action)
        val reject = rejectHold && key.slot in setOf(Slot.HOLD, Slot.LONG_HOLD)
        exchange(Command.WRITE_GESTURES, attempt.writeBody(), bytes(if (reject) 2 else 0))
        if (!reject) table = attempt
        readGestures()
        return !reject
    }

    private fun push(body: ByteArray) {
        if (!state.value.connected) return
        trace.record(false, Packet(Events.PUSH, 255, body))
        current.update { it.push(body) }
    }

    fun simulateGesture(key: Key) {
        if (!state.value.connected) return
        val row = GestureRow.of(key, table.mappings.getValue(key))
        push(bytes(Events.GESTURE_ID) + row.bytes() + bytes(3))
        events.tryEmit(key)
    }

    fun simulateBattery(left: Int, right: Int, case: Int) {
        require(listOf(left, right, case).all { it in 0..100 })
        val s = state.value
        push(bytes(Events.BATTERY_ID, 3, 1, left or if (s.left.wear == Wear.IN_CASE) 128 else 0,
            2, right or if (s.right.wear == Wear.IN_CASE) 128 else 0, 3, case))
    }

    fun simulateWear(left: Wear, right: Wear) {
        fun bits(wear: Wear) = when (wear) {
            Wear.IN_CASE -> 4
            Wear.IN_EAR -> 3
            Wear.OUT -> 1
            Wear.UNKNOWN -> 255
        }
        push(bytes(Events.WEAR_ID, 2, 1, bits(left), 2, bits(right)))
        current.update { it.copy(left = it.left.copy(charging = left == Wear.IN_CASE),
            right = it.right.copy(charging = right == Wear.IN_CASE)) }
    }

    fun simulateAnc(mode: Anc) {
        push(bytes(Events.ANC_ID) + AncCodec.set(mode, false))
    }

    override suspend fun setAnc(mode: Anc): Boolean {
        if (!state.value.connected) return false
        exchange(Command.SET_ANC, AncCodec.set(mode, false))
        simulateAnc(mode)
        return true
    }
    override suspend fun setGame(on: Boolean) = change { it.copy(game = on) }
    override suspend fun setDual(on: Boolean) = change {
        it.copy(dual = on, peers = it.peers.map { peer -> peer.copy(connected = peer.current || (on && peer.connected)) })
    }
    override suspend fun setWearDetection(on: Boolean) = change { it.copy(wearDetection = on) }
    override suspend fun setBass(level: Int?) = (level == null || level in -8..5) && change { it.copy(bass = level) }
    override suspend fun setEq(gains: List<Int>) = gains.size == 6 && gains.all { it in -6..6 } &&
        change { it.copy(eq = gains.toList(), preset = null) }
    override suspend fun setPreset(id: Int) = id in state.value.presets && change { it.copy(preset = id) }
    override suspend fun setSpatial(on: Boolean) = change { it.copy(spatial = on) }
    override suspend fun setPrompt(level: Int) = level in 1..10 && change { it.copy(prompt = level) }
    override suspend fun find(on: Boolean) = change { it.copy(ringing = on) }
    override suspend fun fitTest(on: Boolean) = change { it.copy(fit = if (on) "Left good · Right good (mock)" else null) }
    override suspend fun setPeer(index: Int, connect: Boolean): Boolean {
        if (state.value.dual != true || state.value.peers.getOrNull(index)?.current != false) return false
        return change { it.copy(peers = it.peers.mapIndexed { i, peer ->
            if (peer.current) peer else peer.copy(connected = if (connect) i == index else i != index && peer.connected)
        }) }
    }
}
