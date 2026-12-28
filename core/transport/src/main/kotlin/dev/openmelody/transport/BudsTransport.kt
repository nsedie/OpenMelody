package dev.openmelody.transport

import dev.openmelody.protocol.*
import kotlinx.coroutines.flow.*

enum class Mode { AUTO, CLASSIC, BLE, MOCK }

data class BleConfig(
    val token: String = OpoV1.TOKEN,
    val helloMs: Long = 2000L,
    val paceMs: Long = 1500L,
    val observedMapping: Boolean = false
) {
    init {
        OpoV1.register(token)
        require(helloMs in 50L..10000L && paceMs in 50L..10000L)
    }
}

data class Bud(val battery: Int? = null, val charging: Boolean = false, val wear: Wear = Wear.UNKNOWN)
data class Peer(val name: String, val connected: Boolean, val current: Boolean = false)

data class BudsState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val mode: Mode = Mode.AUTO,
    val deviceId: String = "",
    val message: String = "",
    val left: Bud = Bud(),
    val right: Bud = Bud(),
    val case: Bud = Bud(),
    val caseSeen: Long? = null,
    val mappings: Map<Key, Action> = emptyMap(),
    val unknownSlots: List<String> = emptyList(),
    val firmware: String? = null,
    val anc: Anc? = null,
    val ancModes: Set<Anc> = emptySet(),
    val game: Boolean? = null,
    val lastGameChange: Long? = null,
    val priorGame: Boolean? = null,
    val wearDetection: Boolean? = null,
    val dual: Boolean? = null,
    val bass: Int? = null,
    val bassRange: IntRange? = null,
    val eq: List<Int> = emptyList(),
    val canEq: Boolean = false,
    val presets: Map<Int, String> = emptyMap(),
    val preset: Int? = null,
    val spatial: Boolean? = null,
    val prompt: Int? = null,
    val canFind: Boolean = false,
    val canFit: Boolean = false,
    val gestureEventsOffered: Boolean = false,
    val fit: String? = null,
    val testingFit: Boolean = false,
    val peers: List<Peer> = emptyList(),
    val canManagePeers: Boolean = false,
    val goldenSound: Boolean? = null,
    val ringing: Boolean = false
)

interface BudsTransport {
    val state: StateFlow<BudsState>
    val log: StateFlow<List<String>>
    val gestures: SharedFlow<Key>
    suspend fun connect()
    suspend fun disconnect()
    suspend fun refresh()
    suspend fun readGestures(): Map<Key, Action>
    /** Return the write ACK. UI must always compare a fresh read with the requested assignment. */
    suspend fun writeGesture(key: Key, action: Action): Boolean
    suspend fun setAnc(mode: Anc): Boolean
    suspend fun setGame(on: Boolean): Boolean
    suspend fun setDual(on: Boolean): Boolean
    suspend fun setWearDetection(on: Boolean): Boolean
    suspend fun setBass(level: Int?): Boolean
    suspend fun setEq(gains: List<Int>): Boolean
    suspend fun setPreset(id: Int): Boolean
    suspend fun setSpatial(on: Boolean): Boolean
    suspend fun setPrompt(level: Int): Boolean
    suspend fun find(on: Boolean): Boolean
    suspend fun fitTest(on: Boolean): Boolean
    suspend fun setPeer(index: Int, connect: Boolean): Boolean
}

/** A bounded packet log. Only these non-identifying records can disclose payloads. */
internal class Trace {
    val lines = MutableStateFlow<List<String>>(emptyList())
    fun note(line: String) = lines.update { (it.takeLast(159) + line) }

    fun record(tx: Boolean, packet: Packet) {
        val visible = when (packet.command) {
            Events.PUSH -> packet.data.isNotEmpty() && packet.data.u(0) in setOf(
                Events.BATTERY_ID, Events.WEAR_ID, Events.ANC_ID, Events.FIT_ID, Events.GAME_ID, Events.GESTURE_ID
            )
            Events.SWITCHES, Events.BASS, Events.PRESET -> true
            else -> Command.entries.any { cmd ->
                cmd != Command.PEERS && cmd != Command.CUSTOM && cmd != Command.SAVE_CUSTOM && cmd != Command.FIRMWARE &&
                    (packet.command == cmd.id || packet.command == cmd.reply)
            }
        }
        val frame = Framer.encode(packet).first()
        val bytes = if (visible) frame.take(120).toByteArray().hex() +
            if (frame.size > 120) " …" else "" else frame.take(7).toByteArray().hex() + " [private]"
        note((if (tx) "TX  " else "RX  ") + bytes)
    }
}
