package dev.openmelody

import androidx.core.content.edit

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.*
import android.content.*
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import dev.openmelody.data.*
import dev.openmelody.dsp.*
import dev.openmelody.gestures.*
import dev.openmelody.protocol.*
import dev.openmelody.transport.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.DateFormat
import java.util.*

val Context.melody get() = applicationContext as MelodyApp
fun Context.has(permission: String) = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
fun Context.nearby() = Build.VERSION.SDK_INT < 31 || has(Manifest.permission.BLUETOOTH_CONNECT)

data class Session(val buds: BudsTransport, val controls: GestureController) {
    val demo get() = buds is MockNordBuds3ProTransport
}

class MelodyApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val prefs by lazy { getSharedPreferences("device", MODE_PRIVATE) }
    val store by lazy { Store(this) }
    val dsp by lazy { DspController(this) }
    val wellness by lazy { Wellness(this) }
    val simulator by lazy { MockNordBuds3ProTransport() }
    val preferredMode get() = startupMode(prefs.getString("mode", null))
    val session by lazy { MutableStateFlow(makeSession(WaitingForDevice(preferredMode))) }
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 10)
    val codec = MutableStateFlow<String?>(null)
    val breadcrumb by lazy { MutableStateFlow(prefs.getString("last", null)) }
    val cycle by lazy {
        MutableStateFlow(prefs.getString("cycle",null)?.split(",")?.mapNotNull { s ->
            Anc.entries.find { it.name == s }
        }?.takeIf { it.size >= 2 } ?: listOf(Anc.ANC, Anc.TRANSPARENCY, Anc.OFF))
    }
    var foreground = false
    private val switching = Mutex()
    private var selectedAddress: String? = null
    val monitoringDevice get() = selectedAddress != null && nearby()
    private var manualDisconnect = false
    var serviceRunning = false
    var bleConfig = BleConfig()
    private val actions = Mutex()
    private var ring: Job? = null
    val ringing = MutableStateFlow(false)

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            runCatching { store.savedAudio()?.let { dsp.restore(it) } }
            dsp.state.map { it.settings }.distinctUntilChanged().collectLatest {
                delay(300)
                runCatching { store.saveAudio(it.toJson()) }
            }
        }
        scope.launch {
            session.collectLatest { current ->
                var previous: BudsState? = null
                current.buds.state.collect { now ->
                    val before = previous
                    previous = now
                    if (!current.demo) dsp.route(selectedAddress.takeIf { nearby() })
                    if (!now.connected) codec.value = null
                    if (!current.demo && before?.connected == true && !now.connected) captureLocation()
                    if (ringing.value && (!now.connected || now.left.wear != Wear.OUT || now.right.wear != Wear.OUT)) stopFind()
                    if (now.connected) update(current, before, now)
                    if (before?.connected != now.connected || before.left != now.left ||
                        before.right != now.right || before.case != now.case || before.anc != now.anc) {
                        refreshWidgets()
                    }
                }
            }
        }
    }

    private fun makeSession(buds: BudsTransport) = Session(buds, GestureController(this, scope, buds) {
        when (it) {
            PhoneAction.ANC_CYCLE -> command("CYCLE")
            PhoneAction.TOGGLE_DSP -> command("DSP")
            PhoneAction.TOGGLE_GAME -> command("GAME")
            else -> Unit
        }
    })

    fun enter() {
        val current = session.value
        val state = current.buds.state.value
        if (manualDisconnect || current.demo || state.connected || state.connecting || switching.isLocked) return
        connectPreferred(preferredMode, paired())
    }

    fun connectPreferred(mode: Mode, devices: List<BluetoothDevice>): Boolean {
        val address = startupAddress(prefs.getString("paired", null), devices.map { it.address }) ?: return false
        switchTo(mode, devices.first { it.address == address })
        return true
    }

    @SuppressLint("MissingPermission")
    fun paired(): List<BluetoothDevice> = if (!nearby()) emptyList() else runCatching {
        getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty().filter {
            it.name.orEmpty().contains("Nord Buds 3 Pro", ignoreCase = true)
        }
    }.getOrDefault(emptyList())

    fun tell(text: String) { messages.tryEmit(text) }

    fun switchTo(mode: Mode, device: BluetoothDevice? = null) {
        if (session.value.controls.state.value.busy || switching.isLocked) {
            return tell("Wait for the current operation to finish")
        }
        if (mode != Mode.MOCK && (device == null || !nearby())) return tell("Select paired Nord Buds 3 Pro first")
        scope.launch {
            switching.withLock {
                val old = session.value
                if (old.controls.state.value.busy) {
                    tell("Wait for the controls read-back to finish")
                    return@withLock
                }
                if (mode != Mode.MOCK && device != null) {
                    if (!startServiceForAudio(real = true)) return@withLock
                    prefs.edit { putString("paired", device.address).putString("mode", mode.name) }
                }
                manualDisconnect = false
                ring?.cancelAndJoin()
                wellness.cancelTimer()
                old.controls.close()
                runCatching { old.buds.disconnect() }
                dsp.route(null)
                selectedAddress = device?.address?.takeUnless { mode == Mode.MOCK }
                val transport = if (mode == Mode.MOCK || device == null) simulator
                    else NordConnection(device, mode, bleConfig, this@MelodyApp)
                session.value = makeSession(transport)
                if (transport === simulator) {
                    if (wellness.sound.value == null) stopService(Intent(this@MelodyApp, BudsService::class.java))
                    else startServiceForAudio(real = false)
                }
                runCatching { transport.connect() }.onFailure { tell("Connection failed. Check Bluetooth and retry.") }
            }
        }
    }

    fun disconnect() {
        manualDisconnect = true
        scope.launch {
            switching.withLock {
                ring?.cancelAndJoin()
                selectedAddress = null
                dsp.route(null)
                wellness.cancelTimer()
                runCatching { session.value.buds.disconnect() }
                wellness.stop()
                stopService(Intent(this@MelodyApp, BudsService::class.java))
            }
        }
    }

    fun startServiceForAudio(real: Boolean = monitoringDevice): Boolean = runCatching {
        ContextCompat.startForegroundService(this, Intent(this, BudsService::class.java).putExtra("real", real))
        true
    }.getOrElse { tell("Open the app and grant Nearby devices to start the service"); false }

    fun send(label: String, operation: suspend BudsTransport.() -> Boolean) {
        val target = session.value.buds
        scope.launch {
            actions.withLock {
                if (!target.state.value.connected || target !== session.value.buds) return@withLock tell("Connect first")
                val success = runCatching { target.operation() }.getOrDefault(false)
                if (!success) tell("$label unavailable or rejected by the buds")
                runCatching { store.record("${if (target === simulator) "Mock" else "Device"} · $label · ${if (success) "OK" else "Unavailable"}") }
            }
        }
    }

    fun command(name: String) {
        val s = session.value.buds.state.value
        when (name) {
            "DSP", "DSP_ON", "DSP_OFF" -> if (name == "DSP" || (name == "DSP_ON") != dsp.state.value.settings.enabled) dsp.toggle()
            "LOCK" -> session.value.controls.toggleLock()
            "GAME", "GAME_ON", "GAME_OFF" -> send("Game mode") { s.game != null && setGame(if (name == "GAME") s.game == false else name == "GAME_ON") }
            "DUAL" -> send("Dual connection") { s.dual != null && setDual(s.dual == false) }
            "CYCLE" -> send("Noise control") {
                val list = cycle.value.filter { it in s.ancModes }
                list.isNotEmpty() && setAnc(list[(list.indexOf(s.anc) + 1) % list.size])
            }
            "ANC", "TRANSPARENCY", "OFF" -> send("Noise control") { Anc.valueOf(name) in s.ancModes && setAnc(Anc.valueOf(name)) }
        }
    }

    fun find() {
        if (ring?.isActive == true) return
        val buds = session.value.buds
        ring = scope.launch {
            val s = buds.state.value
            if (!s.connected || !s.canFind || s.left.wear != Wear.OUT || s.right.wear != Wear.OUT) {
                tell("Both earbuds must report Out")
                return@launch
            }
            ringing.value = true
            try {
                if (buds.find(true)) delay(8000) else tell("Find command unavailable")
            } catch (_: Exception) {
                if (isActive) tell("Check the earbuds")
            } finally {
                withContext(NonCancellable) {
                    val ended = runCatching { buds.find(false) }.getOrDefault(false)
                    if (!ended) tell("Stop not confirmed. Keep both buds out of your ears.")
                }
                ringing.value = false
            }
        }
    }

    fun stopFind() { ring?.cancel() }

    private suspend fun update(session: Session, before: BudsState?, now: BudsState) {
        val fresh = before?.connected != true
        val changed = fresh || now.left.battery != before.left.battery ||
            now.right.battery != before.right.battery || now.case.battery != before.case.battery
        if (changed && listOf(now.left, now.right, now.case).any { it.battery != null }) {
            val time = System.currentTimeMillis()
            val sample = Sample(time, if (session.demo) "Mock" else "064414", now.left.battery, now.right.battery, now.case.battery)
            runCatching { store.dao.sample(sample); store.dao.prune(time - 30L * 86400000L) }
        }
        val events = mutableListOf<String>()
        if (fresh) {
            events.add("Connected")
            if (!session.demo && prefs.getBoolean("popup",false)) notifyUser("Nord Buds 3 Pro connected", "Open the control deck", 5)
        }
        fun both(s: BudsState?, wear: Wear) = s?.left?.wear == wear && s.right.wear == wear
        if (both(now,Wear.IN_EAR) && !both(before,Wear.IN_EAR)) events.add("Both in ear")
        if (both(now,Wear.IN_CASE) && !both(before,Wear.IN_CASE)) events.add("Both in case")
        if (changed) {
            val level = listOfNotNull(now.left.battery,now.right.battery).minOrNull() ?: 101
            val last = listOfNotNull(before?.left?.battery,before?.right?.battery).minOrNull() ?: 101
            if (listOf(10,20).any { level <= it && last > it }) {
                events.add("Battery low")
                if (!session.demo) notifyUser("Earbud battery low", "Lower earbud at $level%", 6)
                else tell("Mock · Lower earbud at $level%")
            }
        }
        if (events.isNotEmpty() && !session.demo) {
            store.dao.rules().first().filter { it.event in events }.forEach {
                if (session === this.session.value) command(it.command)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun captureLocation() {
        if (!prefs.getBoolean("locate",false) || !foreground || !has(Manifest.permission.ACCESS_COARSE_LOCATION)) return
        runCatching {
            val manager = getSystemService(LocationManager::class.java) ?: return
            val fix = manager.getProviders(true).mapNotNull { provider ->
                runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
            }.maxByOrNull { it.time } ?: return
            if (System.currentTimeMillis() - fix.time > 15 * 60_000) return
            val time = DateFormat.getDateTimeInstance().format(Date(fix.time))
            val value = String.format(Locale.US,"%.5f, %.5f · ±%.0f m · %s",fix.latitude,fix.longitude,fix.accuracy,time)
            prefs.edit { putString("last",value) }
            breadcrumb.value = value
        }
    }

    fun codecFor(address: String?, value: String?) {
        if (address != null && address == selectedAddress && session.value.buds.state.value.connected) codec.value = value
    }
}
