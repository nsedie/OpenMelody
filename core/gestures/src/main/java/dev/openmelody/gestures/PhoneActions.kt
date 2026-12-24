package dev.openmelody.gestures

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.speech.tts.TextToSpeech
import android.text.format.DateFormat
import android.view.KeyEvent
import dev.openmelody.transport.BudsState
import java.util.Date
import java.util.Locale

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
                PhoneAction.SPEAK -> speak(buds)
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

    private fun seek(delta: Long) {
        if (context.getSystemService(NotificationManager::class.java)
                ?.isNotificationListenerAccessGranted(listener) != true
        ) {
            report("Enable media seek access under Android actions first.")
            return
        }
        val player = context.getSystemService(MediaSessionManager::class.java)
            ?.getActiveSessions(listener)?.firstOrNull()
        val state = player?.playbackState
        if (player == null || state == null || state.position < 0 ||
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
    }

    private fun speak(buds: BudsState) {
        close()
        val ticket = generation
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
                    val voice = if (status == TextToSpeech.SUCCESS) {
                        engine.voices?.firstOrNull {
                            it.locale.language == Locale.ENGLISH.language && !it.isNetworkConnectionRequired
                        }
                    } else null
                    voice != null && engine.setVoice(voice) == TextToSpeech.SUCCESS &&
                        engine.speak(message, TextToSpeech.QUEUE_FLUSH, null, "status") == TextToSpeech.SUCCESS
                }.getOrDefault(false)
                if (!success) report("Install an offline English text-to-speech voice for spoken updates.")
            }
        }
        handler.postDelayed({ if (ticket == generation) close() }, 20_000)
    }

    fun close() {
        generation++
        speech?.shutdown()
        speech = null
    }
}
