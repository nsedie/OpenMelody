package dev.openmelody.transport

import android.bluetooth.BluetoothDevice
import android.content.Context
import dev.openmelody.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

/**
 * Auto and Classic fall back to GATT when the headset service owns the RFCOMM socket.
 * Each attempt has a new reader and pending-reply table. Explicit disconnect cancels
 * in-flight connect, reads and backoff. The UI observes state rather than blocking.
 */
open class NordConnection(
    private val device: BluetoothDevice,
    private val mode: Mode,
    private val config: BleConfig = BleConfig(),
    context: Context
) : BudsTransport {
    init { require(mode != Mode.MOCK) }

    private val app = context.applicationContext
    private val trace = Trace()
    private val events = MutableSharedFlow<Key>(extraBufferCapacity = 16)
    private val current = MutableStateFlow(BudsState(deviceId = device.address, mode = mode))
    override val state = current.asStateFlow()
    override val log = trace.lines.asStateFlow()
    override val gestures = events.asSharedFlow()
    private val life = Mutex()
    private val transactions = Mutex()
    private var worker: Job? = null
    @Volatile private var active: WireSession? = null

    override suspend fun connect() {
        life.withLock {
            if (worker?.isActive == true) return
            current.update { it.copy(connecting = true, message = "Connecting…") }
            worker = CoroutineScope(Dispatchers.IO).launch { reconnect() }
        }
    }

    override suspend fun disconnect() {
        life.withLock {
            if (state.value.ringing) withTimeoutOrNull(4000) { find(false) }
            if (state.value.testingFit) withTimeoutOrNull(4000) { fitTest(false) }
            worker?.cancelAndJoin()
            worker = null
            current.update { it.copy(connected = false, connecting = false, ringing = false, testingFit = false, message = "Disconnected") }
        }
    }

    private fun stopped(message: String) {
        current.update { it.copy(connected = false, connecting = false, ringing = false, message = message) }
    }

    private suspend fun reconnect() {
        val order = if (mode == Mode.BLE) listOf(Mode.BLE) else listOf(Mode.CLASSIC, Mode.BLE)
        var attempts = 0
        while (attempts < 3 && currentCoroutineContext().isActive) {
            var retry = false
            for (bearer in order) {
                val fallback = bearer == Mode.BLE && mode != Mode.BLE
                val hint = if (fallback) "Classic unavailable. The system headset service or HeyMelody may be using it. Trying BLE." else "Opening " + bearer.name
                current.update {
                    BudsState(mode = bearer, deviceId = it.deviceId, connecting = true, message = hint,
                        case = it.case, caseSeen = it.caseSeen)
                }
                trace.note(hint)
                val link = if (bearer == Mode.CLASSIC) ClassicLink(device, trace) else GattLink(app, device)
                val start = System.nanoTime()
                try {
                    link.open()
                    coroutineScope {
                        val session = WireSession(link, config, trace, current, events)
                        val reader = launch { session.receive() }
                        try {
                            session.initialize()
                            active = session
                            current.update { it.copy(
                                connected = true, connecting = false,
                                message = if (fallback) "Using BLE. The system service or HeyMelody may hold Classic." else ""
                            ) }
                            val fitTimeout = launch {
                                current.map { it.testingFit }.distinctUntilChanged().collectLatest { measuring ->
                                    if (measuring) {
                                        delay(15_000)
                                        if (current.value.testingFit && active === session) fitTest(false)
                                    }
                                }
                            }
                            try {
                                session.readExtras()
                                while (isActive && reader.isActive) {
                                    delay(300_000)
                                    transactions.withLock { session.refresh() }
                                }
                            } finally { fitTimeout.cancel() }
                        } finally {
                            reader.cancel()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: DifferentProduct) {
                    stopped("Unexpected model. Only 064414 is supported.")
                    return
                } catch (_: SecurityException) {
                    stopped("Grant Nearby devices access and reconnect.")
                    return
                } catch (_: Exception) {
                    trace.note("Link unavailable · " + bearer.name)
                    if (state.value.connected) {
                        // A stable session earns a fresh retry budget.
                        if ((System.nanoTime() - start) / 1_000_000 > 120_000) attempts = 0
                        retry = true
                    }
                } finally {
                    active = null
                    link.close()
                }
                if (retry) break
            }
            attempts++
            if (attempts < 3) {
                current.update { it.copy(
                    connected = false, connecting = true, ringing = false, message = "Link lost. Retrying " + attempts + "/2…"
                ) }
                delay(1000L shl attempts)
            }
        }
        stopped("No link. Open the lid, close HeyMelody and reconnect. The OS headset service can block Classic.")
    }

    private suspend fun perform(block: suspend WireSession.() -> Boolean): Boolean {
        val session = active ?: return false
        return transactions.withLock {
            if (session !== active) return@withLock false
            try {
                session.block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                trace.note("Command unavailable")
                false
            }
        }
    }

    override suspend fun refresh() { perform { refresh(); true } }

    override suspend fun readGestures(): Map<Key, Action> = transactions.withLock {
        active?.readTable()?.mappings ?: throw IOException("No valid gesture table")
    }

    override suspend fun writeGesture(key: Key, action: Action) = perform { changeGesture(key, action) }
    override suspend fun setAnc(mode: Anc) = perform { setAnc(mode) }
    override suspend fun setGame(on: Boolean) = perform { toggle(Switches.GAME, on) }
    override suspend fun setDual(on: Boolean) = perform { toggle(Switches.DUAL, on) }
    override suspend fun setWearDetection(on: Boolean) = perform { toggle(Switches.WEAR, on) }
    override suspend fun setBass(level: Int?) = perform { setBass(level) }
    override suspend fun setEq(gains: List<Int>) = perform { setEq(gains) }
    override suspend fun setPreset(id: Int) = perform { setPreset(id) }
    override suspend fun setSpatial(on: Boolean) = perform { toggle(Switches.SPATIAL, on) }
    override suspend fun setPrompt(level: Int) = perform { setPrompt(level) }
    override suspend fun find(on: Boolean) = perform { find(on) }
    override suspend fun fitTest(on: Boolean) = perform { fitTest(on) }
    // No 064414 evidence for connect/disconnect writes. Never risk issuing an unpair.
    override suspend fun setPeer(index: Int, connect: Boolean) = false
}

class RfcommTransport(device: BluetoothDevice, context: Context) :
    NordConnection(device, Mode.CLASSIC, context = context)

class BleOpoV1Transport(device: BluetoothDevice, context: Context, config: BleConfig = BleConfig()) :
    NordConnection(device, Mode.BLE, config, context)
