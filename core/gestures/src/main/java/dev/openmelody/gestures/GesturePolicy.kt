package dev.openmelody.gestures

import dev.openmelody.protocol.Action
import dev.openmelody.protocol.Key
import dev.openmelody.protocol.Side
import dev.openmelody.protocol.Slot
import dev.openmelody.protocol.Wear
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

enum class Verdict { VERIFIED, REJECTED, UNSUPPORTED, UNCONFIRMED }

data class Attempt(val requested: Action, val verdict: Verdict)

internal typealias Assignments = Map<Key, Action>

object GesturePolicy {
    val seekSlots = Side.entries.associate { Key(it, Slot.TRIPLE) to Action.VOICE_ASSISTANT }

    fun seekAction(key: Key): PhoneAction? = when {
        key !in seekSlots -> null
        key.side == Side.LEFT -> PhoneAction.SEEK_BACK
        else -> PhoneAction.SEEK_FORWARD
    }

    fun nativeAction(action: PhoneAction): Action? = when (action) {
        PhoneAction.PLAY_PAUSE -> Action.PLAY_PAUSE
        PhoneAction.NEXT -> Action.NEXT
        PhoneAction.PREVIOUS -> Action.PREVIOUS
        PhoneAction.VOLUME_UP -> Action.VOLUME_UP
        PhoneAction.VOLUME_DOWN -> Action.VOLUME_DOWN
        PhoneAction.ANC_CYCLE -> Action.ANC_CYCLE
        PhoneAction.TOGGLE_GAME -> Action.GAME_MODE
        else -> null
    }

    internal fun clearedBindings(results: Map<Key, Attempt>) =
        results.filterValues { it.verdict == Verdict.VERIFIED }.keys

    val rightHold = Key(Side.RIGHT, Slot.HOLD)
    // Ordinary assignments for the 064414 default profile. See PROTOCOL_NOTES.md.
    val factory = buildMap {
        for (side in Side.entries) {
            put(Key(side, Slot.SINGLE), Action.NONE)
            put(Key(side, Slot.DOUBLE), Action.NEXT)
            put(Key(side, Slot.TRIPLE), Action.PREVIOUS)
            put(Key(side, Slot.HOLD), Action.ANC_CYCLE)
            put(Key(side, Slot.LONG_HOLD), Action.NONE)
        }
    }
    val quickPreset = linkedMapOf(
        rightHold to Action.PLAY_PAUSE,
        Key(Side.LEFT, Slot.HOLD) to Action.ANC_CYCLE,
        Key(Side.LEFT, Slot.LONG_HOLD) to Action.VOLUME_DOWN,
        Key(Side.RIGHT, Slot.LONG_HOLD) to Action.VOLUME_UP
    )

    fun choices(slot: Slot, unlocked: Boolean): List<Action> {
        if (unlocked) return Action.entries
        return when (slot) {
            Slot.HOLD -> listOf(Action.ANC_CYCLE)
            Slot.LONG_HOLD -> listOf(Action.VOLUME_DOWN, Action.VOLUME_UP, Action.NONE)
            Slot.SINGLE -> listOf(Action.PLAY_PAUSE, Action.NONE)
            Slot.DOUBLE -> listOf(Action.PLAY_PAUSE, Action.NEXT, Action.PREVIOUS, Action.GAME_MODE, Action.VOICE_ASSISTANT)
            Slot.TRIPLE -> listOf(Action.NEXT, Action.PREVIOUS, Action.GAME_MODE, Action.VOICE_ASSISTANT)
        }
    }

    internal fun solo(left: Wear, right: Wear): Side? = when {
        left == Wear.UNKNOWN || right == Wear.UNKNOWN -> null
        left == Wear.IN_CASE && right != Wear.IN_CASE -> Side.RIGHT
        right == Wear.IN_CASE && left != Wear.IN_CASE -> Side.LEFT
        else -> null
    }

    internal fun oneBud(side: Side): Assignments = mapOf(
        Key(side, Slot.SINGLE) to Action.PLAY_PAUSE,
        Key(side, Slot.DOUBLE) to Action.NEXT,
        Key(side, Slot.TRIPLE) to Action.PREVIOUS
    )

    // Do not overwrite a new assignment made elsewhere while a profile was active.
    internal fun restore(current: Assignments, saved: Assignments, applied: Assignments) =
        saved.filter { (key, previous) ->
            key in applied && current[key] == applied[key] && current[key] != previous
        }
}

/**
 * The ACK and a subsequent table read must agree. A read is attempted even on
 * NACK or a lost response. Never fill in a missing slot from the requested map.
 */
internal class GestureWriter(
    private val read: suspend () -> Assignments,
    private val write: suspend (Key, Action) -> Boolean
) {
    suspend fun apply(initial: Assignments, requested: Assignments): Map<Key, Attempt> {
        val results = linkedMapOf<Key, Attempt>()
        var current = initial
        for ((key, action) in requested) {
            if (key !in current) {
                results[key] = Attempt(action, Verdict.UNSUPPORTED)
                continue
            }
            val ack = tryIo { write(key, action) }
            val after = tryIo { read() }
            val verdict = when {
                ack == false -> Verdict.REJECTED
                after?.get(key) == null -> Verdict.UNCONFIRMED
                after[key] != action -> Verdict.REJECTED
                ack != true -> Verdict.UNCONFIRMED
                else -> Verdict.VERIFIED
            }
            results[key] = Attempt(action, verdict)
            if (after == null || key !in after) break
            current = after
            // A later write can cause firmware to undo an earlier assignment.
            for ((prior, attempt) in results) {
                if (attempt.verdict == Verdict.VERIFIED && after[prior] != attempt.requested) {
                    results[prior] = attempt.copy(verdict = Verdict.REJECTED)
                }
            }
        }
        return results
    }

    private suspend fun <T> tryIo(block: suspend () -> T): T? = try {
        block()
    } catch (_: TimeoutCancellationException) {
        null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
