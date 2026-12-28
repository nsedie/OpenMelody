package dev.openmelody.gestures

import dev.openmelody.protocol.Action
import dev.openmelody.protocol.Key
import dev.openmelody.protocol.Side
import dev.openmelody.protocol.Slot
import dev.openmelody.protocol.Wear
import dev.openmelody.transport.MockNordBuds3ProTransport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class GesturePolicyTest {
    private val right = GesturePolicy.rightHold
    private val original = mapOf(right to Action.ANC_CYCLE)
    private val wanted = mapOf(right to Action.PLAY_PAUSE)

    @Test fun tripleSeekRoutesOnlyTheTwoTripleSlots() {
        for (side in Side.entries) for (slot in Slot.entries) {
            val key = Key(side, slot)
            val expected = when {
                slot != Slot.TRIPLE -> null
                side == Side.LEFT -> PhoneAction.SEEK_BACK
                else -> PhoneAction.SEEK_FORWARD
            }
            assertEquals(expected, GesturePolicy.seekAction(key))
        }
    }

    @Test fun onlyNativeControlsHaveEarbudCodes() {
        assertEquals(Action.PLAY_PAUSE, GesturePolicy.nativeAction(PhoneAction.PLAY_PAUSE))
        assertEquals(Action.GAME_MODE, GesturePolicy.nativeAction(PhoneAction.TOGGLE_GAME))
        assertNull(GesturePolicy.nativeAction(PhoneAction.SPEAK))
        assertNull(GesturePolicy.nativeAction(PhoneAction.SEEK_FORWARD))
        assertTrue(Action.VOICE_ASSISTANT in GesturePolicy.choices(Slot.TRIPLE, false))
    }

    @Test fun onlyConfirmedChangesReplacePhoneBindings() {
        val left = Key(Side.LEFT, Slot.TRIPLE)
        for (verdict in Verdict.entries) {
            val results = mapOf(left to Attempt(Action.VOICE_ASSISTANT, verdict))
            assertEquals(verdict == Verdict.VERIFIED, left in GesturePolicy.clearedBindings(results))
        }
    }

    @Test fun mockHoldAcceptanceRejectionAndReconnect() = runBlocking {
        val buds = MockNordBuds3ProTransport()
        buds.connect()
        assertEquals(GesturePolicy.factory, buds.readGestures())
        val writer = GestureWriter(buds::readGestures, buds::writeGesture)
        buds.rejectHold = true
        assertEquals(Verdict.REJECTED, writer.apply(buds.readGestures(), wanted)[right]?.verdict)
        assertEquals(Action.ANC_CYCLE, buds.readGestures()[right])
        buds.rejectHold = false
        assertEquals(Verdict.VERIFIED, writer.apply(buds.readGestures(), wanted)[right]?.verdict)
        buds.disconnect()
        buds.connect()
        assertEquals(Action.PLAY_PAUSE, buds.readGestures()[right])
        assertEquals(Action.ANC_CYCLE, buds.readGestures()[Key(Side.LEFT, Slot.HOLD)])
        buds.rejectHold = true
        assertEquals(Verdict.REJECTED, writer.apply(buds.readGestures(), wanted)[right]?.verdict)
    }

    @Test fun laterWriteCannotLeaveStaleSuccessOnPriorSlot() = runBlocking {
        val other = Key(Side.LEFT, Slot.HOLD)
        val start = original + (other to Action.NONE)
        val request = wanted + (other to Action.PLAY_PAUSE)
        var current = start
        val writer = GestureWriter({ current }) { key, action ->
            current = start + (key to action)
            true
        }
        val result = writer.apply(start, request)
        assertEquals(Verdict.REJECTED, result[right]?.verdict)
        assertEquals(Verdict.VERIFIED, result[other]?.verdict)
    }

    @Test fun everySlotCanOfferEveryAction() {
        assertEquals(5, Slot.entries.size)
        Slot.entries.forEach {
            assertEquals(Action.entries, GesturePolicy.choices(it, true))
        }
        assertFalse(Action.PLAY_PAUSE in GesturePolicy.choices(Slot.HOLD, false))
        assertEquals(Action.PLAY_PAUSE, GesturePolicy.quickPreset[right])
        assertEquals(Action.VOLUME_UP, GesturePolicy.quickPreset[Key(Side.RIGHT, Slot.LONG_HOLD)])
        assertEquals(Action.VOLUME_DOWN, GesturePolicy.quickPreset[Key(Side.LEFT, Slot.LONG_HOLD)])
    }

    @Test fun everyPresetWriteHasItsOwnReadBack() = runBlocking {
        val requested = GesturePolicy.quickPreset
        val table = requested.mapValues { Action.NONE }.toMutableMap()
        val operations = mutableListOf<String>()
        val writer = GestureWriter(
            read = { operations += "read"; table.toMap() },
            write = { key, action -> operations += "write"; table[key] = action; true }
        )
        val results = writer.apply(table.toMap(), requested)
        assertEquals(4, results.size)
        assertTrue(results.values.all { it.verdict == Verdict.VERIFIED })
        assertEquals(List(4) { listOf("write", "read") }.flatten(), operations)
    }

    @Test fun firmwareIgnoringAnAcknowledgedChangeIsDetected() = runBlocking {
        val writer = GestureWriter({ original }) { _, _ -> true }
        assertEquals(Verdict.REJECTED, writer.apply(original, wanted)[right]?.verdict)
    }

    @Test fun lostResponseAndNackStillReadBack() = runBlocking {
        var reads = 0
        val nack = GestureWriter({ reads++; original }) { _, _ -> false }
        assertEquals(Verdict.REJECTED, nack.apply(original, wanted)[right]?.verdict)
        val lost = GestureWriter({ reads++; wanted }) { _, _ -> throw IOException() }
        assertEquals(Verdict.UNCONFIRMED, lost.apply(original, wanted)[right]?.verdict)
        assertEquals(2, reads)
    }

    @Test fun absentSlotsAreNeverProbedByGuessing() = runBlocking {
        val writer = GestureWriter({ error("read") }) { _, _ -> error("write") }
        assertEquals(Verdict.UNSUPPORTED, writer.apply(emptyMap(), wanted)[right]?.verdict)
    }

    @Test fun failedReadStopsRemainingWrites() = runBlocking {
        var writes = 0
        val writer = GestureWriter({ throw IOException() }) { _, _ -> writes++; true }
        val results = writer.apply(GesturePolicy.quickPreset, GesturePolicy.quickPreset)
        assertEquals(Verdict.UNCONFIRMED, results[right]?.verdict)
        assertEquals(1, writes)
    }

    @Test fun soloRequiresOneKnownBudInCase() {
        assertNull(GesturePolicy.solo(Wear.UNKNOWN, Wear.IN_CASE))
        assertNull(GesturePolicy.solo(Wear.IN_CASE, Wear.IN_CASE))
        assertNull(GesturePolicy.solo(Wear.IN_EAR, Wear.OUT))
        assertEquals(Side.RIGHT, GesturePolicy.solo(Wear.IN_CASE, Wear.OUT))
        assertEquals(Side.LEFT, GesturePolicy.solo(Wear.IN_EAR, Wear.IN_CASE))
        val taps = GesturePolicy.oneBud(Side.LEFT)
        assertTrue(taps.keys.all { it.side == Side.LEFT })
        assertEquals(setOf(Action.PLAY_PAUSE, Action.NEXT, Action.PREVIOUS), taps.values.toSet())
    }

    @Test fun rollbackOnlyTouchesUnmodifiedTemporarySlots() {
        assertEquals(original, GesturePolicy.restore(wanted, original, wanted))
        assertTrue(GesturePolicy.restore(mapOf(right to Action.NEXT), original, wanted).isEmpty())
        assertTrue(GesturePolicy.restore(emptyMap(), original, wanted).isEmpty())
    }
}
