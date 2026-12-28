package dev.openmelody.gestures

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.MediaPlayer
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.format.DateFormat
import android.view.KeyEvent
import dev.openmelody.transport.BudsState
import java.util.Date
import java.util.Locale
import java.io.File

/** Android permits active-session access for enabled listeners. No notification callbacks or storage. */
class PlayerAccess : NotificationListenerService()

enum class PhoneAction(val title: String) {
    PLAY_PAUSE("Play / Pause"),
    NEXT("Next"),
    PREVIOUS("Previous"),
    SEEK_FORWARD("Seek +10 s"),
    SEEK_BACK("Seek −10 s"),
    MUTE("Mute / unmute"),
    VOLUME_UP("Volume up"),
    VOLUME_DOWN("Volume down"),
    ANC_CYCLE("Cycle ANC"),
    TOGGLE_DSP("Toggle A-Audio Elite"),
    TOGGLE_GAME("Toggle game mode"),
    TOGGLE_LOCK("Toggle Touch Lock"),
    SPEAK("Speak time and battery"),
    LAUNCH("Launch app"),
    TASKER("Send Tasker broadcast")
}

internal class PhoneActions(
    private val context: Context,
    private val command: (PhoneAction) -> Unit,
    private val report: (String) -> Unit
) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val listener = ComponentName(context, PlayerAccess::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var speech: TextToSpeech? = null
    private var clip: File? = null
    private var player: MediaPlayer? = null
    private var generation = 0

    fun run(action: PhoneAction, buds: BudsState, appPackage: String, source: String) {
        try {
            when (action) {
                PhoneAction.PLAY_PAUSE -> mediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                PhoneAction.NEXT -> mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                PhoneAction.PREVIOUS -> mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                PhoneAction.SEEK_FORWARD -> seek(10_000)
                PhoneAction.SEEK_BACK -> seek(-10_000)
                PhoneAction.VOLUME_UP -> volume(AudioManager.ADJUST_RAISE)
                PhoneAction.VOLUME_DOWN -> volume(AudioManager.ADJUST_LOWER)
                PhoneAction.MUTE -> volume(AudioManager.ADJUST_TOGGLE_MUTE)
                PhoneAction.SPEAK -> speak(buds, source == "voice")
                PhoneAction.LAUNCH -> {
                    val intent = context.packageManager.getLaunchIntentForPackage(appPackage)
                    if (intent == null || appPackage == context.packageName) {
                        report("Choose an installed app under Android actions.")
                        return
                    }
                    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                PhoneAction.TASKER -> context.sendBroadcast(
                    Intent("dev.openmelody.GESTURE")
                        .setPackage("net.dinglisch.android.taskerm")
                        .putExtra("source", source)
                )
                else -> command(action)
            }
        } catch (_: RuntimeException) {
            report("Android could not run “${action.title}”. Check the player and app permissions.")
        }
    }

    private fun mediaKey(code: Int) {
        val manager = requireNotNull(audio)
        val now = SystemClock.uptimeMillis()
        manager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        manager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
    }

    private fun volume(direction: Int) {
        requireNotNull(audio).adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
    }

    fun canSeek() = context.getSystemService(NotificationManager::class.java)
        ?.isNotificationListenerAccessGranted(listener) == true

    private fun seek(delta: Long) {
        if (!canSeek()) {
            report("Enable media seek access under Android actions first.")
            return
        }
        val manager = requireNotNull(context.getSystemService(MediaSessionManager::class.java))
        val sessions = manager.getActiveSessions(listener)
        val playing = sessions.filter { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        val target = if (android.os.Build.VERSION.SDK_INT >= 33)
            runCatching { manager.mediaKeyEventSession }.getOrNull() else null
        val candidates = playing.ifEmpty { sessions.filter { it.playbackState?.state == PlaybackState.STATE_PAUSED } }
        val player = candidates.singleOrNull() ?: candidates.firstOrNull { it.sessionToken == target }
        if (player == null) {
            report("Start the video you want to seek and pause other players.")
            return
        }
        val state = player.playbackState
        if (state == null || state.position < 0 ||
            state.actions and PlaybackState.ACTION_SEEK_TO == 0L
        ) {
            report("The current player does not support seeking.")
            return
        }
        val elapsed = if (state.state == PlaybackState.STATE_PLAYING && state.lastPositionUpdateTime > 0) {
            ((SystemClock.elapsedRealtime() - state.lastPositionUpdateTime) * state.playbackSpeed).toLong()
        } else 0L
        val end = player.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)
            ?.takeIf { it > 0 } ?: Long.MAX_VALUE
        player.transportControls.seekTo((state.position + elapsed + delta).coerceIn(0, end))
        report("Sent ${if (delta > 0) "+10" else "−10"} s to ${player.packageName}.")
    }

    private fun speak(buds: BudsState, viaVoice: Boolean) {
        close()
        val ticket = generation
        val device = buds.deviceId
        val start = SystemClock.elapsedRealtime()
        val file = File.createTempFile("announcement-", ".wav", context.cacheDir)
        clip = file
        val message = buildString {
            append(DateFormat.getTimeFormat(context).format(Date()))
            buds.left.battery?.let { append(". Left ${it} percent") }
            buds.right.battery?.let { append(". Right ${it} percent") }
        }
        speech = TextToSpeech(context) { status ->
            handler.post {
                if (ticket != generation) return@post
                val engine = speech ?: return@post
                val success = runCatching {
                    if (status != TextToSpeech.SUCCESS) return@runCatching false
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        private fun show(text: String) = handler.post { if (ticket == generation) report(text) }
                        override fun onStart(id: String?) { show("Preparing time and battery…") }
                        override fun onDone(id: String?) {
                            // Some headsets briefly reserve the audio link for their shortcut tone.
                            val wait = if (viaVoice) (850L - (SystemClock.elapsedRealtime() - start)).coerceAtLeast(0L) else 0L
                            handler.postDelayed({
                                if (ticket == generation) playAnnouncement(file, device)
                            }, wait)
                        }
                        @Deprecated("Required for older speech engines")
                        override fun onError(id: String?) { show("Speech failed. Check the installed English voice.") }
                    })
                    val voices = engine.voices.orEmpty().filter {
                        it.locale.language == Locale.ENGLISH.language && !it.isNetworkConnectionRequired &&
                            TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty()
                    }.sortedByDescending { it == engine.defaultVoice }
                    voices.any { engine.setVoice(it) == TextToSpeech.SUCCESS } &&
                        engine.synthesizeToFile(message, android.os.Bundle(), file, "status") == TextToSpeech.SUCCESS
                }.getOrDefault(false)
                if (!success) report("Install an offline English text-to-speech voice for spoken updates.")
            }
        }
        handler.postDelayed({ if (ticket == generation) close() }, 20_000)
    }

    private fun playAnnouncement(file: File, device: String) {
        fun finish(text: String) {
            if (clip != file) return
            report(text)
            close()
        }
        runCatching {
            val buds = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP && it.address.equals(device, ignoreCase = true)
            } ?: return finish("Connect your Nord Buds for media audio to hear the announcement.")
            val output = MediaPlayer()
            player = output
            output.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            output.setDataSource(file.absolutePath)
            output.setOnCompletionListener { finish("Time and battery announcement finished.") }
            output.setOnErrorListener { _, _, _ -> finish("Could not play the announcement."); true }
            output.setOnPreparedListener {
                if (player === it) {
                    runCatching {
                        check(it.setPreferredDevice(buds))
                        it.start()
                        report("Speaking time and battery…")
                    }.onFailure { finish("Check the Nord Buds media connection.") }
                }
            }
            output.prepareAsync()
        }.onFailure { finish("Could not play the announcement.") }
    }

    fun close() {
        generation++
        player?.release()
        player = null
        speech?.shutdown()
        speech = null
        clip?.delete()
        clip = null
    }
}
