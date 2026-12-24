package dev.openmelody

import android.Manifest
import android.app.*
import android.bluetooth.*
import android.content.*
import android.content.pm.ServiceInfo
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import dev.openmelody.protocol.Anc
import dev.openmelody.transport.BudsState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

private const val LIVE = "connected"
private const val ALERTS = "battery"
private fun Context.openApp() = PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
private fun Context.channels(): NotificationManager {
    val manager = getSystemService(NotificationManager::class.java)!!
    manager.createNotificationChannel(NotificationChannel(LIVE,"Connected device",NotificationManager.IMPORTANCE_LOW))
    manager.createNotificationChannel(NotificationChannel(ALERTS,"Battery and connection",NotificationManager.IMPORTANCE_HIGH))
    return manager
}

fun Context.notifyUser(title: String, detail: String, id: Int) {
    if (Build.VERSION.SDK_INT >= 33 && !has(Manifest.permission.POST_NOTIFICATIONS)) return
    channels().notify(id, NotificationCompat.Builder(this,ALERTS).setSmallIcon(R.drawable.ic_mark)
        .setContentTitle(title).setContentText(detail).setContentIntent(openApp()).setAutoCancel(true).build())
}

class BudsService : Service() {
    private var watching: Job? = null
    private var receiverRegistered = false
    private val listener = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(context: Context, intent: Intent) {
            if (Build.VERSION.SDK_INT < 33) return
            val device = IntentCompat.getParcelableExtra(intent,BluetoothDevice.EXTRA_DEVICE,BluetoothDevice::class.java)
            val status = IntentCompat.getParcelableExtra(intent, BluetoothCodecStatus.EXTRA_CODEC_STATUS,BluetoothCodecStatus::class.java)
            melody.codecFor(device?.address, when (status?.codecConfig?.codecType) {
                BluetoothCodecConfig.SOURCE_CODEC_TYPE_AAC -> "AAC"
                BluetoothCodecConfig.SOURCE_CODEC_TYPE_SBC -> "SBC"
                else -> null
            })
        }
    }

    override fun onBind(intent: Intent?) = null

    private fun listenForCodec() {
        if (Build.VERSION.SDK_INT < 33 || receiverRegistered) return
        receiverRegistered = runCatching {
            ContextCompat.registerReceiver(this,listener,IntentFilter("android.bluetooth.a2dp.profile.action.CODEC_CONFIG_CHANGED"),
                Manifest.permission.BLUETOOTH_PRIVILEGED,null,ContextCompat.RECEIVER_EXPORTED)
            true
        }.getOrDefault(false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            melody.disconnect()
            return START_NOT_STICKY
        }
        val real = intent?.getBooleanExtra("real",false) == true && nearby()
        val playback = melody.wellness.sound.value != null
        if (!real && !playback) { stopSelf(); return START_NOT_STICKY }
        channels()
        val mask = if (Build.VERSION.SDK_INT >= 29) {
            (if (real) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0) or
                (if (playback) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)
        } else 0
        try {
            ServiceCompat.startForeground(this,14,notification(null),mask)
        } catch (_: RuntimeException) {
            melody.tell("Service could not start. Check Bluetooth and open OpenMelody.")
            stopSelf()
            return START_NOT_STICKY
        }
        melody.serviceRunning = true
        melody.wellness.monitor()
        if (real) {
            melody.dsp.start()
            listenForCodec()
        } else {
            melody.dsp.stop()
            if (receiverRegistered) unregisterReceiver(listener)
            receiverRegistered = false
        }
        watching?.cancel()
        watching = melody.scope.launch {
            melody.session.collectLatest { current ->
                combine(current.buds.state,melody.dsp.state.map { it.active }.distinctUntilChanged(),melody.wellness.sound) { state, _, _ -> notification(state) }
                    .collect { note ->
                        if (Build.VERSION.SDK_INT < 33 || has(Manifest.permission.POST_NOTIFICATIONS)) channels().notify(14,note)
                    }
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(state: BudsState?): Notification {
        val stop = PendingIntent.getService(this,1,Intent(this,BudsService::class.java).setAction("stop"),PendingIntent.FLAG_IMMUTABLE)
        val sound = melody.wellness.sound.value
        val title = if (sound != null) "Focus · $sound" else "Nord Buds 3 Pro"
        val text = if (state?.connected == true && !melody.session.value.demo)
            "L ${pct(state.left.battery)}   R ${pct(state.right.battery)}   Case ${pct(state.case.battery)}   ·   ${state.anc?.label() ?: "Connected"}" +
                if (melody.dsp.state.value.active) "   ·   DSP" else ""
        else if (sound != null) "Playing locally" else if (state == null || state.connecting) "Connecting to earbuds"
        else if (melody.dsp.state.value.active) "DSP active · Controls offline" else "Waiting for Nord Buds 3 Pro"
        return NotificationCompat.Builder(this,LIVE).setContentTitle(title).setContentText(text)
            .setContentIntent(openApp()).setSmallIcon(R.drawable.ic_mark).setOngoing(true).setSilent(true)
            .addAction(R.drawable.ic_mark,"Stop",stop).build()
    }

    override fun onDestroy() {
        watching?.cancel()
        if (receiverRegistered) unregisterReceiver(listener)
        melody.serviceRunning = false
        melody.wellness.endMonitor()
        melody.dsp.stop()
        if (melody.wellness.sound.value != null) melody.wellness.stop()
        super.onDestroy()
    }
}

fun pct(value: Int?) = value?.let { "$it%" } ?: "—"
fun Anc.label() = if (this == Anc.ANC) "ANC" else name.lowercase().replaceFirstChar { it.uppercase() }

class AutomationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.melody
        if (intent.action != "dev.openmelody.CONTROL") return
        val token = app.prefs.getString("automation",null) ?: return
        if (token.isBlank() || intent.getStringExtra("token") != token) return
        val action = intent.getStringExtra("command") ?: return
        if (app.session.value.buds.state.value.connected) app.command(action)
    }
}

abstract class ControlTile(private val command: String) : TileService() {
    private var job: Job? = null
    override fun onStartListening() {
        super.onStartListening()
        job?.cancel()
        job = melody.scope.launch {
            melody.session.collectLatest { session ->
                combine(session.buds.state,session.controls.state,melody.dsp.state) { b, g, d ->
                    if (!b.connected || session.demo) null
                    else when (command) {
                        "CYCLE" -> b.anc?.let { it != Anc.OFF }
                        "TRANSPARENCY" -> b.anc?.let { it == Anc.TRANSPARENCY }
                        "GAME" -> b.game
                        "DSP" -> d.settings.enabled
                        "LOCK" -> g.locked.takeIf { b.mappings.isNotEmpty() }
                        else -> b.dual
                    }
                }.distinctUntilChanged().collect {
                    qsTile?.apply {
                        state = when (it) { null -> Tile.STATE_UNAVAILABLE; true -> Tile.STATE_ACTIVE; false -> Tile.STATE_INACTIVE }
                        updateTile()
                    }
                }
            }
        }
    }
    override fun onStopListening() { job?.cancel(); super.onStopListening() }
    override fun onClick() {
        super.onClick()
        if (qsTile?.state != Tile.STATE_UNAVAILABLE && !melody.session.value.demo)
            melody.command(if (command == "TRANSPARENCY" && qsTile?.state == Tile.STATE_ACTIVE) "OFF" else command)
    }
}
class CycleTile : ControlTile("CYCLE")
class TransparentTile : ControlTile("TRANSPARENCY")
class GameTile : ControlTile("GAME")
class EliteTile : ControlTile("DSP")
class LockTile : ControlTile("LOCK")
class DualTile : ControlTile("DUAL")
