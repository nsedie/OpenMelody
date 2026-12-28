package dev.openmelody.gestures

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.edit
import dev.openmelody.protocol.Action
import dev.openmelody.protocol.Key
import dev.openmelody.protocol.Side
import dev.openmelody.protocol.Slot
import dev.openmelody.transport.BudsTransport
import dev.openmelody.transport.MockNordBuds3ProTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class GestureState(
    val busy: Boolean = false,
    val message: String = "",
    val attempts: Map<Key, Attempt> = emptyMap(),
    val unlocked: Boolean = false,
    val locked: Boolean = false,
    val autoSolo: Boolean = false,
    val solo: Side? = null,
    val pendingRestore: Boolean = false,
    val voiceEnabled: Boolean = false,
    val voiceAction: PhoneAction = PhoneAction.PLAY_PAUSE,
    val rawActions: Map<Key, PhoneAction> = emptyMap(),
    val observed: Set<Key> = emptySet(),
    val tripleSeek: Boolean = false,
    val seekSignal: Action = Action.VOICE_ASSISTANT,
    val appPackage: String = ""
) {
    val temporaryProfile get() = locked || solo != null || pendingRestore
}

private fun Key.id() = "${side.name}.${slot.name}"
private val allKeys = Side.entries.flatMap { side -> Slot.entries.map { Key(side, it) } }

/** One instance per transport. A transport switch cancels pending device operations. */
class GestureController(
    context: Context,
    scope: CoroutineScope,
    private val transport: BudsTransport,
    onAction: (PhoneAction) -> Unit
) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("gestures", Context.MODE_PRIVATE)
    private val voiceAlias = ComponentName(app.packageName, "${app.packageName}.VoiceCommand")
    private val active = CoroutineScope(
        scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]) + Dispatchers.Main.immediate
    )
    private val io = Mutex()
    private val mutable = MutableStateFlow(
        GestureState(
            voiceEnabled = app.packageManager.getComponentEnabledSetting(voiceAlias) ==
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            voiceAction = phoneSetting("voice") ?: PhoneAction.PLAY_PAUSE,
            rawActions = allKeys.mapNotNull { key -> phoneSetting("raw.${key.id()}")?.let { key to it } }.toMap(),
            appPackage = prefs.getString("package", "").orEmpty()
        )
    )
    val state = mutable.asStateFlow()
    val buds = transport.state
    val simulated = transport is MockNordBuds3ProTransport

    private val phone = PhoneActions(
        app,
        { if (it == PhoneAction.TOGGLE_LOCK) toggleLock() else onAction(it) },
        ::report
    )
    private var lastTrigger: Pair<String, Long>? = null

    init {
        active.launch {
            buds.map { it.connected to it.deviceId }.distinctUntilChanged().collect { (connected, _) ->
                val pending = connected && saved("override").isNotEmpty()
                mutable.update {
                    it.copy(
                        attempts = emptyMap(), observed = emptySet(), locked = false, autoSolo = false, solo = null,
                        tripleSeek = connected && prefs.getBoolean("${deviceKey()}.tripleSeek", false),
                        seekSignal = Action.entries.find { a -> a.name == prefs.getString("${deviceKey()}.signal", null) }
                            ?: Action.VOICE_ASSISTANT,
                        pendingRestore = pending, unlocked = false,
                        message = if (pending) "A temporary profile is still saved. Restore it before editing." else ""
                    )
                }
            }
        }
        active.launch {
            buds.map { GesturePolicy.solo(it.left.wear, it.right.wear) }.distinctUntilChanged().collect {
                // Coalesce the two wear notifications when both buds move together.
                delay(500)
                if (state.value.autoSolo && !state.value.locked && state.value.solo != currentSolo()) {
                    operation { profile(false, true) }
                }
            }
        }
        active.launch {
            transport.gestures.collect { key ->
                mutable.update { it.copy(observed = it.observed + key) }
                val s = state.value
                if (s.tripleSeek && key in GesturePolicy.seekSlots) {
                    if ((s.seekSignal != Action.VOICE_ASSISTANT || s.voiceEnabled) && !s.temporaryProfile && !s.busy &&
                        buds.value.mappings[key] == s.seekSignal) {
                        GesturePolicy.seekAction(key)?.let { trigger(it, key.id()) }
                        if (s.seekSignal == Action.GAME_MODE) restoreGameAfterTap()
                    }
                } else s.rawActions[key]?.let { trigger(it, key.id()) }
            }
        }
    }

    private var gameRestore: Job? = null
    private fun restoreGameAfterTap() {
        val tap = System.nanoTime()
        val device = deviceKey()
        gameRestore?.cancel()
        gameRestore = active.launch {
            delay(160)
            val current = buds.value
            if (!current.connected || deviceKey() != device || !state.value.tripleSeek ||
                state.value.seekSignal != Action.GAME_MODE || state.value.busy) return@launch
            val before = current.priorGame
            val changed = current.lastGameChange
            if (before == null || changed == null || changed - tap !in -450_000_000L..200_000_000L) {
                report("Check Game mode. No matching change was received.")
                return@launch
            }
            if (current.game != before && !transport.setGame(before))
                report("Check Game mode. Restoring it could not be verified.")
        }
    }

    private fun currentSolo() = buds.value.let { GesturePolicy.solo(it.left.wear, it.right.wear) }

    private fun report(text: String) = mutable.update { it.copy(message = text) }

    private fun phoneSetting(name: String) =
        PhoneAction.entries.find { it.name == prefs.getString(name, null) }

    fun setUnlocked(value: Boolean) = mutable.update { it.copy(unlocked = value) }

    fun setVoice(enabled: Boolean) {
        try {
            app.packageManager.setComponentEnabledSetting(
                voiceAlias,
                if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
            mutable.update { it.copy(voiceEnabled = enabled) }
        } catch (_: RuntimeException) {
            report("This phone could not register the voice shortcut.")
        }
    }

    fun setPhoneAction(key: Key?, action: PhoneAction?) {
        if (key == null) {
            if (action == null) return
            prefs.edit { putString("voice", action.name) }
            mutable.update { it.copy(voiceAction = action) }
        } else {
            prefs.edit { putString("raw.${key.id()}", action?.name) }
            mutable.update {
                it.copy(rawActions = if (action == null) it.rawActions - key else it.rawActions + (key to action))
            }
        }
    }

    fun setLaunchPackage(value: String) {
        prefs.edit { putString("package", value) }
        mutable.update { it.copy(appPackage = value) }
    }

    fun handleVoiceCommand() {
        // The same touch produces an ear-specific F1 event and an unlabelled
        // Android voice intent, in either order. Only F1 may seek in split mode.
        val s = state.value
        if (s.voiceEnabled && !(s.tripleSeek && s.seekSignal == Action.VOICE_ASSISTANT) && !simulated)
            trigger(s.voiceAction, "voice")
    }

    fun setTripleSeek(enabled: Boolean, signal: Action = Action.VOICE_ASSISTANT) = operation {
        requireManual()
        if (!enabled) {
            saveSeek(false)
            report("Separate seeks off. Reassign the two slots to change their built-in action.")
            return@operation
        }
        check(!simulated && phone.canSeek()) { "Enable OpenMelody notification access first." }
        val table = read()
        check(signal in listOf(Action.NONE, Action.VOICE_ASSISTANT, Action.GAME_MODE))
        if (signal == Action.GAME_MODE) check(buds.value.game != null) { "Game mode status is unavailable." }
        val target = GesturePolicy.seekSlots.mapValues { signal }
        check(table.keys.containsAll(target.keys)) { "Both triple taps must be reported." }
        val changes = target.filter { (key, action) -> table[key] != action }
        if (changes.isNotEmpty()) {
            val results = write(table, changes)
            if (GesturePolicy.clearedBindings(results) != changes.keys) return@operation
        }
        val verified = read()
        check(target.all { (key, action) -> verified[key] == action }) { "Triple taps could not be verified." }
        if (signal == Action.VOICE_ASSISTANT) {
            setVoice(true)
            if (!state.value.voiceEnabled) return@operation
        }
        target.keys.forEach { setPhoneAction(it, null) }
        saveSeek(true, signal)
        report("Triple taps verified. Left rewinds 10 s and right advances 10 s.")
    }

    private fun saveSeek(enabled: Boolean, signal: Action = state.value.seekSignal) {
        val id = deviceKey()
        prefs.edit {
            putBoolean("$id.tripleSeek", enabled)
            putString("$id.signal", signal.name)
        }
        mutable.update { it.copy(tripleSeek = enabled, seekSignal = signal) }
    }

    fun testSpeech() = trigger(PhoneAction.SPEAK, "preview")
    fun hasSeekAccess() = phone.canSeek()
    fun testSeek(forward: Boolean) =
        trigger(if (forward) PhoneAction.SEEK_FORWARD else PhoneAction.SEEK_BACK, "preview")

    private fun trigger(action: PhoneAction, source: String) {
        if (!buds.value.connected || state.value.locked && action != PhoneAction.TOGGLE_LOCK) return
        val now = SystemClock.elapsedRealtime()
        if (lastTrigger?.let { (last, time) -> source == last && now - time < 300 } == true) return
        lastTrigger = source to now
        if (simulated) {
            report("Mock event · ${action.title}. No phone action sent.")
        } else {
            phone.run(action, buds.value, state.value.appPackage, source)
        }
    }

    fun inspectSlots() = operation {
        val table = read()
        val unknown = buds.value.unknownSlots
        val holds = table.keys.filter { it.slot == Slot.LONG_HOLD }.map { it.side.name.lowercase() }
        val found = holds.joinToString().ifEmpty { "no confirmed row" }
        report("${table.size} recognized slots. Long hold · $found." +
            if (unknown.isNotEmpty()) " Unrecognized · ${unknown.joinToString()}" else "")
    }

    fun probeRightHold() = change(mapOf(GesturePolicy.rightHold to Action.PLAY_PAUSE))
    fun probeLongHold() = change(mapOf(Key(Side.RIGHT, Slot.LONG_HOLD) to Action.PLAY_PAUSE))

    fun assign(key: Key, action: Action) {
        if (action in GesturePolicy.choices(key.slot, state.value.unlocked)) change(mapOf(key to action))
    }

    // A voice command carries no ear or slot ID. Only change the shared shortcut
    // after explicit confirmation and a successful read-back for this slot.
    fun assignVoice(key: Key, action: PhoneAction) = operation {
        requireManual()
        check(!simulated && Action.VOICE_ASSISTANT in GesturePolicy.choices(key.slot, state.value.unlocked))
        val results = write(read(), mapOf(key to Action.VOICE_ASSISTANT))
        if (results[key]?.verdict == Verdict.VERIFIED) {
            setVoice(true)
            if (state.value.voiceEnabled) {
                if (state.value.tripleSeek) saveSeek(false)
                setPhoneAction(null, action)
                setPhoneAction(key, null)
                report("Voice assistant verified on buds. Try the gesture and select OpenMelody if prompted.")
            }
        }
    }

    fun quickPreset() = change(GesturePolicy.quickPreset)

    fun restoreControls(factory: Boolean) = operation {
        requireManual()
        val table = read()
        val original = if (factory) GesturePolicy.factory else saved("initial")
        val differences = original.filter { (key, action) -> table[key] != action }
        when {
            original.isEmpty() -> report("No baseline controls were captured on this device.")
            differences.isEmpty() -> report("These controls already match the saved baseline.")
            else -> clearVerified(write(table, differences))
        }
    }

    private fun requireManual() {
        check(!state.value.temporaryProfile) { "Restore the temporary profile before changing slots." }
    }

    private fun change(request: Assignments) = operation {
        requireManual()
        clearVerified(write(read(), request))
    }

    private fun clearVerified(results: Map<Key, Attempt>) {
        if (simulated) return
        for (key in GesturePolicy.clearedBindings(results)) {
            if (key in GesturePolicy.seekSlots && state.value.tripleSeek) saveSeek(false)
            if (key in state.value.rawActions) setPhoneAction(key, null)
        }
    }

    fun toggleLock() = operation {
        profile(!state.value.locked, state.value.autoSolo)
    }

    fun setAutoSolo(enabled: Boolean) = operation { profile(state.value.locked, enabled) }
    fun restoreProfile() = operation { profile(false, false) }

    // Each rollback is durable before the first write. A disconnect, process death
    // or new connection never authorizes further writes to a different device.
    private suspend fun Session.profile(lock: Boolean, auto: Boolean) {
        val side = if (auto && !lock) currentSolo() else null
        mutable.update { it.copy(locked = lock, autoSolo = auto, solo = side) }
        val previous = saved("override")
        if (previous.isEmpty() && !lock && side == null) {
            report(if (auto) "Waiting for exactly one bud outside the case." else "Temporary profile off.")
            return
        }
        var table = read()
        if (previous.isNotEmpty()) {
            check(previous.keys.all { it in table }) { "Some slots are missing. Reconnect both buds to restore." }
            val rollback = GesturePolicy.restore(table, saved("original"), previous)
            if (rollback.isNotEmpty()) {
                write(table, rollback)
                table = read()
                check(rollback.all { (key, action) -> table[key] == action }) {
                    "Restoration incomplete. Reconnect and retry."
                }
            }
            save("override", emptyMap())
            mutable.update { it.copy(pendingRestore = false) }
        }
        val target = when {
            lock -> table.mapValues { Action.NONE }
            side != null -> GesturePolicy.oneBud(side)
            else -> {
                report("Temporary controls restored.")
                return
            }
        }.filter { (key, action) -> key in table && table[key] != action }
        if (target.isEmpty()) {
            report(if (lock) "Touch Lock suppresses phone actions. No mapped controls to disable." else "Profile ready.")
            return
        }
        save("original", table.filterKeys { it in target })
        save("override", target)
        mutable.update { it.copy(pendingRestore = true) }
        write(table, target)
    }

    private fun deviceKey() = if (simulated) "mock" else buds.value.deviceId

    private fun saved(name: String): Assignments {
        val rows = prefs.getStringSet("${deviceKey()}.$name", emptySet()).orEmpty()
        return allKeys.mapNotNull { key ->
            Action.entries.firstOrNull { "${key.id()}=${it.name}" in rows }?.let { key to it }
        }.toMap()
    }

    private inner class Session(private val id: String) {
        fun ensureCurrent() {
            check(buds.value.connected && id.isNotBlank() && id == deviceKey()) {
                "Connect your earbuds or start Mock to check the controls."
            }
        }

        suspend fun save(name: String, assignments: Assignments) {
            ensureCurrent()
            val rows = assignments.map { (key, action) -> "${key.id()}=${action.name}" }.toSet()
            val ok = withContext(Dispatchers.IO) {
                // AndroidX edit returns Unit. We must check the commit before any write.
                val editor = prefs.edit().putStringSet("$id.$name", rows)
                editor.commit()
            }
            check(ok) { "Could not save a local recovery copy. Stopped writing." }
            ensureCurrent()
        }

        suspend fun read(): Assignments {
            ensureCurrent()
            val table = transport.readGestures().toMap()
            ensureCurrent()
            if (table.isNotEmpty() && saved("initial").isEmpty()) save("initial", table)
            mutable.update { old ->
                old.copy(attempts = old.attempts.filter { (key, last) ->
                    last.verdict != Verdict.VERIFIED || table[key] == last.requested
                })
            }
            return table
        }

        suspend fun write(table: Assignments, requested: Assignments): Map<Key, Attempt> {
            val writer = GestureWriter(::read) { key, action ->
                ensureCurrent()
                transport.writeGesture(key, action)
            }
            val results = writer.apply(table, requested)
            ensureCurrent()
            val accepted = results.count { it.value.verdict == Verdict.VERIFIED }
            val title = when {
                results.size < requested.size -> "Read-back interrupted. Remaining writes stopped."
                results.values.any { it.verdict == Verdict.REJECTED } -> "REJECTED / NEEDS FALLBACK"
                results.values.any { it.verdict == Verdict.UNSUPPORTED } -> "Missing slot. No write sent for that slot."
                accepted != requested.size -> "Unconfirmed. Check the controls again."
                simulated -> "Verified in Mock"
                else -> "VERIFIED ON BUDS"
            }
            mutable.update {
                it.copy(attempts = (it.attempts - requested.keys) + results, message =
                    "$title · $accepted of ${requested.size} matched with acknowledgement.")
            }
            return results
        }
    }

    private fun operation(block: suspend Session.() -> Unit) {
        val session = Session(deviceKey())
        active.launch {
            io.withLock {
                mutable.update { it.copy(busy = true, message = "Checking controls…") }
                try {
                    session.ensureCurrent()
                    session.block()
                } catch (_: TimeoutCancellationException) {
                    report("Read-back timed out. Reconnect and check the controls.")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: IllegalStateException) {
                    report(e.message ?: "Control table unavailable.")
                } catch (_: Exception) {
                    report("Could not verify controls. Check the link and retry.")
                } finally {
                    mutable.update { it.copy(busy = false) }
                }
            }
        }
    }

    fun close() {
        active.cancel()
        phone.close()
    }
}
