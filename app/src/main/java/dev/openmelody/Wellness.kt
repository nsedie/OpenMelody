package dev.openmelody

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Intent
import android.media.*
import android.os.SystemClock
import android.view.KeyEvent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.random.Random

enum class Noise { Rain, Pink, Brown, White }

/** Streaming, bounded PCM for the requested local noise generators. */
class NoiseStream(private val random: Random = Random.Default) {
    private var brown = 0f
    private var a = 0f
    private var b = 0f
    private var c = 0f
    private var drop = 0f
    fun fill(kind: Noise, buffer: ShortArray) {
        for (i in buffer.indices) {
            val white = random.nextFloat() * 2 - 1
            val sample = when (kind) {
                Noise.White -> white * .4f
                Noise.Brown -> {
                    brown = .996f * brown + .045f * white
                    brown
                }
                Noise.Pink -> {
                    a = .99886f * a + .0555179f * white
                    b = .969f * b + .153852f * white
                    c = .6f * c + .5f * white
                    (a + b + c + white * .25f) * .32f
                }
                Noise.Rain -> {
                    if (random.nextInt(1200) == 0) drop = random.nextFloat()
                    drop *= .993f
                    b = .93f * b + .1f * white
                    (white - b) * (.24f + drop * .6f) + b
                }
            }
            buffer[i] = (sample.coerceIn(-1f,1f) * 7200).toInt().toShort()
        }
    }
}

class Wellness(private val app: MelodyApp) {
    private val audio = app.getSystemService(AudioManager::class.java)!!
    val sound = MutableStateFlow<Noise?>(null)
    val volume = MutableStateFlow(0)
    val cap = MutableStateFlow(app.prefs.getInt("cap", 100))
    val loudSeconds = MutableStateFlow(0L)
    val remaining = MutableStateFlow(0L)
    val gain = MutableStateFlow(.32f)
    private var noiseJob: Job? = null
    private var timer: Job? = null
    private var monitoring: Job? = null
    private var games: Job? = null

    fun monitor() {
        if (monitoring?.isActive == true) return
        monitoring = app.scope.launch {
            while (isActive) {
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val current = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                volume.value = current * 100 / max
                val connected = !app.session.value.demo && app.dsp.routed()
                if (connected && audio.isMusicActive) {
                    if (volume.value >= 70) loudSeconds.value++
                    if (volume.value > cap.value && !audio.isVolumeFixed) {
                        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC,max * cap.value / 100,0) }
                    }
                }
                delay(1000)
            }
        }
        watchGames()
    }

    fun watchGames() {
        games?.cancel()
        val target = app.prefs.getString("gamePackage",null)?.takeIf { it.isNotBlank() } ?: return
        if (!app.serviceRunning) return
        games = app.scope.launch {
            val manager = app.getSystemService(UsageStatsManager::class.java) ?: return@launch
            var last = System.currentTimeMillis() - 60_000
            var previous: Boolean? = null
            var owner: Session? = null
            var top: String? = null
            while (isActive) {
                val now = System.currentTimeMillis()
                val events = withContext(Dispatchers.IO) { runCatching { manager.queryEvents(last,now) }.getOrNull() }
                last = now
                val event = UsageEvents.Event()
                while (events?.hasNextEvent() == true) {
                    events.getNextEvent(event)
                    @Suppress("DEPRECATION")
                    if (event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) top = event.packageName
                }
                val session = app.session.value
                val buds = session.buds.state.value
                if (session !== owner || !buds.connected) {
                    previous = null
                    owner = session
                }
                if (!session.demo && buds.connected && buds.game != null) {
                    if (top == target && previous == null) {
                        previous = buds.game
                        if (previous == false) app.command("GAME_ON")
                    } else if (top != target && previous != null) {
                        if (!previous) app.command("GAME_OFF")
                        previous = null
                    }
                }
                delay(2500)
            }
        }
    }

    fun endMonitor() {
        monitoring?.cancel()
        games?.cancel()
        cancelTimer()
    }

    fun play(kind: Noise) {
        noiseJob?.cancel()
        sound.value = kind
        if (!app.startServiceForAudio()) { sound.value = null; return }
        noiseJob = app.scope.launch(Dispatchers.IO) {
            try {
                val minSize = AudioTrack.getMinBufferSize(48000,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT)
                val track = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(minSize.coerceAtLeast(8192)).build()
                try {
                    val noise = NoiseStream()
                    val data = ShortArray(2048)
                    app.dsp.localSession(track.audioSessionId,true)
                    track.play()
                    while (isActive) {
                        noise.fill(kind,data)
                        track.setVolume(gain.value)
                        check(track.write(data,0,data.size) > 0)
                    }
                } finally {
                    app.dsp.localSession(track.audioSessionId,false)
                    track.release()
                }
            } catch (_: Exception) {
                if (isActive) withContext(Dispatchers.Main) { app.tell("Audio output unavailable"); stop() }
            }
        }
    }

    fun stop() {
        noiseJob?.cancel()
        sound.value = null
        if (!app.monitoringDevice) app.stopService(Intent(app,BudsService::class.java))
        else if (app.serviceRunning) app.startServiceForAudio()
    }

    fun cancelTimer() { timer?.cancel(); remaining.value = 0 }
    fun sleep(minutes: Int) {
        cancelTimer()
        val end = SystemClock.elapsedRealtime() + minutes * 60000L
        timer = app.scope.launch {
            var original = -1
            var applied = -1
            val initialGain = gain.value
            val focus = sound.value != null
            val session = app.session.value
            try {
                while (isActive) {
                    if (session !== app.session.value || (!focus && !app.dsp.routed()) || (focus && sound.value == null)) {
                        app.tell("Sleep timer stopped because the output changed")
                        return@launch
                    }
                    val seconds = (end - SystemClock.elapsedRealtime() + 999) / 1000
                    remaining.value = seconds.coerceAtLeast(0)
                    if (seconds <= 0) break
                    if (seconds <= 20) {
                        if (focus) gain.value = initialGain * seconds / 20f
                        else if (audio.isMusicActive && !audio.isVolumeFixed) {
                            val vol = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                            if (original < 0) original = vol
                            if (applied >= 0 && applied != vol) return@launch
                            applied = (original * seconds / 20).toInt()
                            audio.setStreamVolume(AudioManager.STREAM_MUSIC,applied,0)
                        }
                    }
                    delay(500)
                }
                if (focus) stop()
                else for (action in listOf(KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP)) {
                    audio.dispatchMediaKeyEvent(KeyEvent(action,KeyEvent.KEYCODE_MEDIA_PAUSE))
                }
                delay(500)
            } catch (_: SecurityException) {
                app.tell("Android blocked media volume changes")
            } finally {
                if (focus) gain.value = initialGain
                if (original >= 0 && app.dsp.routed() && applied == audio.getStreamVolume(AudioManager.STREAM_MUSIC)) {
                    runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC,original,0) }
                }
                remaining.value = 0
            }
        }
    }
}
