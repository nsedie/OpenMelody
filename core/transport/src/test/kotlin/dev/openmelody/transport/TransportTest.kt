package dev.openmelody.transport

import dev.openmelody.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test

/** [COMMUNITY-BASELINE-064414] Synthetic transcript. No statuses here are hardware proof. */
class TransportTest {
    private val hold = Key(Side.RIGHT, Slot.HOLD)

    @Test fun gameTriggerRetainsPriorModeAcrossRepeatedReports() {
        val before = BudsState(game = false)
        val enabled = before.push(bytes(Events.GAME_ID, 1))
        assertEquals(true, enabled.game)
        assertEquals(false, enabled.priorGame)
        assertNotNull(enabled.lastGameChange)
        assertEquals(enabled, enabled.push(bytes(Events.GAME_ID, 1)))
        assertEquals(enabled, enabled.push(bytes(Events.GAME_ID, 3)))
        val disabled = enabled.push(bytes(Events.GAME_ID, 0))
        assertEquals(true, disabled.priorGame)
        assertEquals(false, disabled.game)
    }

    @Test fun mockBothWriteOutcomesAndReconnect() = runBlocking {
        val mock = MockNordBuds3ProTransport()
        mock.connect()
        assertEquals(10, mock.readGestures().size)
        mock.rejectHold = true
        assertFalse(mock.writeGesture(hold, Action.PLAY_PAUSE))
        assertEquals(Action.ANC_CYCLE, mock.readGestures()[hold])
        mock.rejectHold = false
        assertTrue(mock.writeGesture(hold, Action.PLAY_PAUSE))
        mock.disconnect()
        assertFalse(mock.writeGesture(hold, Action.NONE))
        mock.connect()
        assertEquals(Action.PLAY_PAUSE, mock.readGestures()[hold])
        val key = Key(Side.LEFT, Slot.LONG_HOLD)
        assertTrue(mock.writeGesture(key, Action.PREVIOUS))
        assertEquals(Action.PREVIOUS, mock.readGestures()[key])
        mock.disconnect()
    }

    @Test fun caseZeroAndMissingKeepLastSeen() {
        val start = BudsState().batteries(bytes(3, 1, 24, 2, 15, 3, 0xB2), 10)
        assertEquals(50, start.case.battery)
        assertTrue(start.case.charging)
        val closed = start.batteries(bytes(2, 2, 11, 3, 0), 20)
        assertEquals(start.case, closed.case)
        assertEquals(10L, closed.caseSeen)
        val reopened = closed.batteries(bytes(1, 3, 50), 30)
        assertEquals(30L, reopened.caseSeen)
        assertFalse(reopened.case.charging)
    }

    @Test fun depletedBudIsNotMistakenForClosedCase() {
        val start = BudsState().batteries(bytes(3, 1, 8, 2, 11, 3, 64), 10)
        val next = start.batteries(bytes(3, 1, 0, 2, 255, 3, 0), 20)
        assertEquals(0, next.left.battery)
        assertEquals(11, next.right.battery)
        assertEquals(64, next.case.battery)
        assertEquals(10L, next.caseSeen)
    }

    @Test fun unsolicitedBatteryWearAncAndCycleAreDistinct() {
        val start = BudsState().push(bytes(Events.BATTERY_ID, 2, 1, 30, 2, 40))
            .push(bytes(Events.WEAR_ID, 2, 1, 7, 2, 4))
            .push(bytes(Events.ANC_ID, 1, 1, 0, 1))
        assertEquals(Wear.IN_EAR, start.left.wear)
        assertEquals(Wear.IN_CASE, start.right.wear)
        assertEquals(40, start.right.battery)
        assertEquals(Anc.TRANSPARENCY, start.anc)
        assertEquals(start, start.push(bytes(Events.ANC_ID, 2, 1, 7)))
        assertEquals(start, start.push(bytes(Events.BATTERY_ID, 3, 2, 40)))
        assertEquals(start, start.push(bytes(Events.WEAR_ID, 2, 1, 0)))
    }

    @Test fun rejectUnknownProductBeforeAnyConfiguration() = runBlocking {
        val fake = ScriptedLink(nord = false)
        val session = WireSession(fake, BleConfig(), Trace(), MutableStateFlow(BudsState()), MutableSharedFlow())
        val reader = launch { session.receive() }
        try {
            session.initialize()
            fail("Accepted unknown product")
        } catch (_: DifferentProduct) {
            assertTrue(fake.requests.all { it.command in listOf(Command.HELLO.id, Command.PRODUCT.id) })
        } finally { reader.cancelAndJoin() }
    }

    @Test fun connectWithoutSubscriptionAckAndRoutePushDuringGestureRead() = runBlocking {
        val fake = ScriptedLink()
        val state = MutableStateFlow(BudsState())
        val trace = Trace()
        val session = WireSession(fake, BleConfig(), trace, state, MutableSharedFlow())
        val reader = launch { session.receive() }
        try {
            withTimeout(1500) { session.initialize() }
            val subscription = fake.requests.single { it.command == Command.SUBSCRIBE.id }
            assertArrayEquals(bytes(2, 2, 1), subscription.data)
            assertEquals(Anc.MAX, state.value.anc)
            assertEquals(Action.ANC_CYCLE, state.value.mappings[hold])
            assertTrue(fake.requests.any { it.command == (Events.TIME or 0x8000) && it.seq == 47 })
            assertTrue(session.changeGesture(hold, Action.PLAY_PAUSE))
            assertEquals(Action.PLAY_PAUSE, session.readTable()!!.mappings[hold])
            assertFalse(session.changeGesture(Key(Side.RIGHT, Slot.LONG_HOLD), Action.PLAY_PAUSE))
            assertEquals(1, fake.requests.count { it.command == Command.WRITE_GESTURES.id })
        } finally { reader.cancelAndJoin() }
    }

    @Test fun redactsPrivateRecordsAndBoundsTrace() {
        val trace = Trace()
        repeat(300) { trace.note("loop") }
        for (id in listOf(Command.PEERS.reply, Command.FIRMWARE.reply, Command.CUSTOM.reply, Events.PUSH)) {
            trace.record(false, Packet(id, 10, bytes(6, 123, 222, 12)))
        }
        assertEquals(160, trace.lines.value.size)
        assertTrue(trace.lines.value.takeLast(4).all { it.endsWith("[private]") && "7B DE" !in it })
    }

    @Test fun gattHandshakePacedWhileTimeArrives() = runBlocking {
        val fake = ScriptedLink(mode = Mode.BLE)
        val state = MutableStateFlow(BudsState())
        val trace = Trace()
        val config = BleConfig("AABBCCDD", 50L, 50L)
        val session = WireSession(fake, config, trace, state, MutableSharedFlow())
        val reader = launch { session.receive() }
        try {
            withTimeout(4000) { session.initialize() }
            assertArrayEquals(OpoV1.hello(), fake.sent[0])
            assertArrayEquals(OpoV1.register(config.token), fake.sent[1])
            assertTrue(fake.requests.any { it.command == (Events.TIME or 0x8000) && it.seq == 47 })
            assertTrue(trace.lines.value.none { "AA BB CC DD" in it })
            assertEquals(Action.ANC_CYCLE, state.value.mappings[hold])
        } finally { reader.cancelAndJoin() }
    }

    private class ScriptedLink(private val nord: Boolean = true, override val mode: Mode = Mode.CLASSIC) : Link {
        private val responses = Channel<ByteArray>(64)
        val requests = mutableListOf<Packet>()
        val sent = mutableListOf<ByteArray>()
        private var table = bytes(1, 2, 1, 4, 8)
        override suspend fun open() {}
        override fun close() { responses.close() }
        override suspend fun read() = responses.receive()
        private fun offer(packet: Packet) {
            check(responses.trySend(Framer.encode(packet).single()).isSuccess)
        }

        override suspend fun write(bytes: ByteArray) {
            sent.add(bytes)
            val request = Framer().feed(bytes).single()
            requests.add(request)
            val data = when (request.command) {
                Command.HELLO.id -> {
                    if (mode == Mode.BLE) offer(Packet(Events.TIME, 47, bytes(0, 0, 0, 0)))
                    bytes(0, 24, 1, 64)
                }
                Command.PRODUCT.id -> bytes(0, 20, if (nord) 68 else 84, 6)
                Command.OFFER.id -> {
                    if (mode == Mode.CLASSIC) offer(Packet(Events.TIME, 47, bytes(0, 0, 0, 0)))
                    bytes(0, 2, 2, 1)
                }
                Command.BATTERY.id -> bytes(0, 2, 1, 60, 2, 80)
                Command.WEAR.id -> bytes(0, 2, 1, 3, 2, 1)
                Command.ANC.id -> bytes(0, 1, 1, 8)
                Command.GESTURES.id -> {
                    offer(Packet(Events.PUSH, 255, bytes(Events.ANC_ID, 1, 1, 16, 0)))
                    offer(Packet(Command.GESTURES.reply, 255, bytes(1)))
                    bytes(0) + table
                }
                Command.WRITE_GESTURES.id -> {
                    table = request.data
                    bytes(0)
                }
                Command.SUBSCRIBE.id, Events.TIME or 0x8000 -> return
                else -> error("Unexpected command")
            }
            offer(Packet(request.command or 0x8000, request.seq, data))
        }
    }
}
