package dev.openmelody.dsp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.MediaRouter
import android.media.audiofx.AudioEffect
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class DspState(
    val settings: DspSettings = DspSettings(),
    val active: Boolean = false,
    val status: String = "Waiting for Nord Buds 3 Pro",
    val possibleConflicts: List<String> = emptyList(),
)

/**
 * The foreground service owns start/stop. An address is a target, never proof of current output.
 * The media route must also match before an effect can be attached, including global session 0.
 */
class DspController(context: Context) {
    private val app = context.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)!!
    private val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val mutable = MutableStateFlow(DspState())
    val state: StateFlow<DspState> = mutable.asStateFlow()
    private val sessions = linkedMapOf<Int, String>()
    private val localSessions = mutableSetOf<Int>()
    private val engine = SessionEngine()
    private val generation = AtomicLong()
    @Volatile private var address: String? = null
    private var monitor: Job? = null
    private var pendingEdit: Job? = null
    private var started = false

    fun start() {
        main.launch {
            if (started) return@launch
            started = true
            val filter = IntentFilter().apply {
                addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
                addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
            }
            // Other media apps must be able to advertise their sessions. Ignore global and voice.
            ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            val handler = Handler(Looper.getMainLooper())
            runCatching { audio.registerAudioDeviceCallback(devices, handler) }
            runCatching { audio.registerAudioPlaybackCallback(playback, handler) }
            worker.launch {
                val conflicts = conflictHints()
                mutable.update { it.copy(possibleConflicts = conflicts) }
            }
            monitor = main.launch {
                // Moving between two already-connected outputs need not add or remove a device.
                while (isActive) {
                    delay(1500)
                    if (address != null && mutable.value.settings.enabled) reconcile()
                }
            }
            reconcile()
        }
    }

    fun stop() {
        main.launch {
            if (!started) return@launch
            started = false
            monitor?.cancel()
            pendingEdit?.cancel()
            sessions.clear()
            address = null
            runCatching { app.unregisterReceiver(receiver) }
            runCatching { audio.unregisterAudioDeviceCallback(devices) }
            runCatching { audio.unregisterAudioPlaybackCallback(playback) }
            reconcile()
        }
    }

    fun route(address: String?) {
        main.launch {
            val next = address?.takeIf { it.isNotBlank() }
            if (this@DspController.address == next) return@launch
            this@DspController.address = next
            reconcile()
        }
    }

    fun routed(): Boolean = address?.let { isTargetRoute(it) } == true

    /** Keep directly owned AudioTracks separate from announcements originating in other apps. */
    fun localSession(id: Int, open: Boolean) {
        if (id <= 0) return
        main.launch {
            val changed = if (open) localSessions.add(id) else localSessions.remove(id)
            if (started && changed) reconcile()
        }
    }

    fun toggle() = edit { it.copy(enabled = !it.enabled) }

    fun restore(json: String): Boolean {
        val s = runCatching { DspSettings.fromJson(json) }.getOrNull() ?: return false
        edit { s }
        return true
    }

    fun edit(transform: (DspSettings) -> DspSettings) {
        main.launch {
            val before = mutable.value.settings
            val next = transform(before)
            if (before == next) return@launch
            mutable.update { it.copy(settings = next) }
            pendingEdit?.cancel()
            pendingEdit = main.launch {
                // Coalesce fine slider movement while keeping bypass immediate.
                if (before.enabled == next.enabled && before.global == next.global) delay(45)
                reconcile()
            }
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val id = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, -1)
            val provider = intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME) ?: return
            if (!started || id <= 0 || provider.isBlank() || provider.length > 255) return
            when (intent.action) {
                AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION -> {
                    if (intent.getIntExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
                        == AudioEffect.CONTENT_TYPE_VOICE) return
                    if (sessions.size >= 12 || id in sessions) return
                    sessions[id] = provider
                }
                AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION -> {
                    if (sessions[id] != provider) return
                    sessions.remove(id)
                }
                else -> return
            }
            reconcile()
        }
    }

    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = reconcile()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = reconcile()
    }
    private val playback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) = reconcile()
    }

    private fun reconcile() {
        val s = mutable.value.settings
        val selected = address
        val reason = when {
            !s.enabled -> "Bypassed"
            !started || selected == null -> "Waiting for Nord Buds 3 Pro"
            !isTargetRoute(selected) -> "Bypassed · Select Nord Buds 3 Pro as media output"
            !s.global && sessions.isEmpty() && localSessions.isEmpty() ->
                "Waiting for a session · Restart playback in your player"
            else -> ""
        }
        val ids = when {
            reason.isNotEmpty() -> emptySet()
            s.global -> setOf(0)
            else -> sessions.keys + localSessions
        }
        val latest = generation.incrementAndGet()
        worker.launch {
            if (generation.get() != latest) return@launch
            val report = engine.apply(ids, s, reason)
            if (generation.get() == latest) {
                mutable.update { it.copy(active = report.active, status = report.status) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun isTargetRoute(selected: String): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            val output = audio.getAudioDevicesForAttributes(media).singleOrNull()
            output != null && matchesOutput(selected, output)
        } else {
            val router = app.getSystemService(MediaRouter::class.java) ?: return@runCatching false
            val route = router.getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO)
            val output = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .singleOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
            route.deviceType == MediaRouter.RouteInfo.DEVICE_TYPE_BLUETOOTH &&
                audio.isBluetoothA2dpOn && output != null && matchesOutput(selected, output)
        }
    }.getOrDefault(false)

    private fun matchesOutput(selected: String, output: AudioDeviceInfo): Boolean {
        if (output.type != AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) return false
        val reported = output.address
        return if (reported.isBlank() || reported == "02:00:00:00:00:00" || reported == "00:00:00:00:00:00") {
            output.productName.contains("Nord Buds 3 Pro", ignoreCase = true)
        } else reported.equals(selected, ignoreCase = true)
    }

    @Suppress("DEPRECATION")
    private fun conflictHints(): List<String> {
        val names = runCatching { AudioEffect.queryEffects()?.map { it.name + " " + it.implementor } }
            .getOrNull().orEmpty()
        return buildList {
            if (runCatching { app.packageManager.getApplicationInfo("com.pittvandewitt.wavelet", 0).enabled }
                    .getOrDefault(false)) add("Wavelet")
            for (name in listOf("Dolby", "Dirac", "Adapt Sound")) {
                if (names.any { it.contains(name, ignoreCase = true) }) add(name)
            }
        }
    }
}
