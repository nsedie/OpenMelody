package dev.openmelody.transport

import dev.openmelody.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

internal class DifferentProduct : IOException()

/** One physical channel epoch. Nothing awaiting a reply is carried across reconnects. */
internal class WireSession(
    private val link: Link,
    private val config: BleConfig,
    private val trace: Trace,
    private val status: MutableStateFlow<BudsState>,
    private val events: MutableSharedFlow<Key>
) {
    private val ble get() = link.mode == Mode.BLE
    val brief get() = ble && !config.observedMapping
    private val framer = Framer()
    private val writer = Mutex()
    private val requests = Mutex()
    private var nextWrite = 0L
    private var sequence = 0
    @Volatile private var bitmap = byteArrayOf()
    @Volatile private var verified = false
    private var lastGesture: Pair<Key, Long>? = null
    private class Pending(val cmd: Command, val seq: Int) {
        val reply = CompletableDeferred<Packet?>()
    }
    private val pending = AtomicReference<Pending?>(null)
    private val connected = CompletableDeferred<Unit>()
    private val features = mutableMapOf<Int, Boolean>()
    private var bassLevel: Int? = null
    private var bassRange: IntRange? = null
    val state get() = status.value

    private fun supported(command: Command) = command.supported(bitmap)

    private suspend fun writeFrame(data: ByteArray, waitMs: Long = config.paceMs) {
        if (ble) delay((nextWrite - System.nanoTime() / 1_000_000).coerceAtLeast(0))
        link.write(data)
        if (ble) nextWrite = System.nanoTime() / 1_000_000 + waitMs
    }

    private suspend fun send(packet: Packet) = writer.withLock {
        trace.record(true, packet)
        // Keep time replies from interrupting a sliced message.
        for (frame in Framer.encode(packet, if (ble) 20 else 660)) writeFrame(frame)
    }

    private suspend fun request(
        cmd: Command, payload: ByteArray = bytes(), wait: Boolean = true
    ): Packet? = requests.withLock {
        if (!supported(cmd) || (!verified && cmd != Command.HELLO && cmd != Command.PRODUCT)) return@withLock null
        currentCoroutineContext().ensureActive()
        sequence = sequence % 190 + 1
        val message = Packet(cmd.id, sequence, payload)
        val item = Pending(cmd, sequence)
        pending.set(item)
        try {
            send(message)
            if (wait) withTimeoutOrNull(2250) { item.reply.await() } else null
        } finally {
            pending.compareAndSet(item, null)
        }
    }

    suspend fun receive() = coroutineScope {
        // Never block the input loop on GATT pacing. An ACK or a push can arrive
        // during the delay between HELLO and REGISTER.
        val times = Channel<Packet>(Channel.CONFLATED)
        val responder = launch {
            for (request in times) send(Events.answerTime(request, System.currentTimeMillis() / 1000))
        }
        try {
            while (currentCoroutineContext().isActive) {
                for (packet in framer.feed(link.read())) {
                    trace.record(false, packet)
                    when (packet.command) {
                        Events.TIME -> times.trySend(packet)
                        Events.PUSH -> {
                            val body = packet.data
                            status.update { it.push(body, brief) }
                            if (verified && body.size >= 6 && body.u(0) == Events.GESTURE_ID) {
                                val key = GestureRow(body.u(1), body.u(2), body.u(3), body.u(4)).key ?: continue
                                val now = System.nanoTime() / 1_000_000
                                val last = lastGesture
                                if (last == null || last.first != key || now - last.second > 350) {
                                    lastGesture = key to now
                                    events.tryEmit(key)
                                }
                            }
                        }
                        Events.SWITCHES -> applySwitches(packet.data)
                        Events.BASS -> applyBass(packet.data)
                        Events.PRESET -> applyPreset(packet.data)
                        Events.CUSTOM -> applyCustom(packet.data)
                        Command.HELLO.reply -> {
                            val expected = if (ble) OpoV1.HELLO_SEQ else pending.get()?.seq
                            if (!connected.isCompleted && packet.seq == expected && packet.ok && packet.data.size >= 2) {
                                bitmap = packet.data.copyOfRange(1, packet.data.size)
                                connected.complete(Unit)
                            }
                        }
                    }
                    val item = pending.get()
                    if (item?.cmd?.reply == packet.command && item.seq == packet.seq) item.reply.complete(packet)
                }
            }
        } finally {
            responder.cancel()
            pending.getAndSet(null)?.reply?.complete(null)
        }
    }

    suspend fun initialize() {
        if (ble) {
            val hello = OpoV1.hello()
            writer.withLock {
                trace.note("TX  " + hello.hex())
                writeFrame(hello, config.helloMs)
                trace.note("TX  REGISTER [private]")
                writeFrame(OpoV1.register(config.token))
            }
        } else {
            request(Command.HELLO)
        }
        if (!connected.isCompleted && withTimeoutOrNull(2500) { connected.await() } == null) {
            throw IOException("No capability response")
        }
        val product = request(Command.PRODUCT) ?: throw IOException("No product reply")
        if (!Reports.isNord(product.data)) throw DifferentProduct()
        verified = true
        val offered = read(Command.OFFER)?.let { data ->
            if (data.isEmpty() || data.u(0) != data.size - 1) emptySet()
            else (1 until data.size).map { data.u(it) }.toSet()
        }.orEmpty()
        val wanted = listOf(Events.WEAR_ID, Events.BATTERY_ID, Events.ANC_ID, Events.FIT_ID, Events.GESTURE_ID)
            .filter { it in offered && (it != Events.FIT_ID || supported(Command.FIT)) }
        if (wanted.isNotEmpty()) {
            if (supported(Command.SUBSCRIBE)) {
                request(Command.SUBSCRIBE, bytes(wanted.size) + wanted.map { it.toByte() }.toByteArray(), wait = false)
            } else {
                wanted.forEach { request(Command.SUBSCRIBE_ONE, bytes(it), wait = false) }
            }
        }
        status.update {
            it.copy(
                canFind = supported(Command.FIND),
                gestureEventsOffered = Events.GESTURE_ID in wanted,
                canFit = supported(Command.FIT) && Events.FIT_ID in wanted,
                ancModes = if (supported(Command.ANC)) Anc.entries.toSet() else emptySet()
            )
        }
        read(Command.BATTERY)?.let { data -> status.update { it.batteries(data) } }
        readWear()
        readAnc()
        if (supported(Command.GESTURES)) readTable()
    }

    /** Optional settings can take several seconds on GATT. Do not delay the controls. */
    suspend fun readExtras() {
        read(Command.FIRMWARE)?.let { data -> status.update { it.copy(firmware = Reports.firmware(data)) } }
        read(Command.SWITCHES, Switches.query())?.let { applySwitches(it) }
        read(Command.BASS)?.let { applyBass(it) }
        read(Command.PRESET)?.let { applyPreset(it) }
        read(Command.CUSTOM)?.let { applyCustom(it) }
        read(Command.PROMPT)?.let { applyPrompt(it) }
        read(Command.PEERS)?.let { data -> status.update { it.paired(data) } }
    }

    suspend fun refresh() {
        read(Command.BATTERY)?.let { data -> status.update { it.batteries(data) } }
        readWear()
        readAnc()
        readTable()
        readExtras()
    }

    private suspend fun read(command: Command, body: ByteArray = bytes()): ByteArray? {
        val reply = request(command, body) ?: return null
        if (!reply.ok) return null
        return reply.data.copyOfRange(1, reply.data.size)
    }

    private suspend fun readWear() {
        val raw = request(Command.WEAR)?.data ?: return
        val body = if (raw.firstOrNull() == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
        status.update { it.wearing(body) }
    }

    private suspend fun readAnc(): Anc? {
        val data = read(Command.ANC, bytes(1, 1)) ?: return null
        val mode = AncCodec.report(data, brief) ?: return null
        status.update { it.copy(anc = mode) }
        return mode
    }

    suspend fun setAnc(mode: Anc): Boolean {
        if (mode !in state.ancModes) return false
        if (request(Command.SET_ANC, AncCodec.set(mode, brief))?.ok != true) return false
        val applied = readAnc() ?: return false
        if (mode == applied || (mode == Anc.ANC && applied != Anc.OFF && applied != Anc.TRANSPARENCY)) return true
        if (ble) status.update { it.copy(message = "ANC read-back differs. Check BLE mode mapping in Lab.") }
        return false
    }

    suspend fun readTable(): GestureTable? {
        val payload = request(Command.GESTURES)?.data ?: return null
        val observed = runCatching { GestureTable.decode(payload) }.getOrNull() ?: return null
        status.update { observed.asState(it) }
        return observed
    }

    suspend fun changeGesture(key: Key, action: Action): Boolean {
        val observed = readTable() ?: return false
        if (key !in observed.mappings) return false
        val desired = observed.withChange(key, action)
        // GestureWriter owns the mandatory post-write read, including negative ACKs.
        return request(Command.WRITE_GESTURES, desired.writeBody())?.ok == true
    }

    @Synchronized
    private fun applySwitches(data: ByteArray) {
        val pairs = Reports.pairs(data)
        pairs.forEach { (id, value) -> if (value in 0..1) features[id] = value == 1 }
        if (!supported(Command.SET_SWITCH)) return
        status.update {
            it.copy(
                game = features[Switches.GAME] ?: it.game, wearDetection = features[Switches.WEAR],
                dual = features[Switches.DUAL], spatial = features[Switches.SPATIAL],
                goldenSound = features[Switches.GOLDEN]
            )
        }
        publishBass()
    }

    suspend fun toggle(id: Int, on: Boolean): Boolean {
        val available = synchronized(this) { id in features }
        if (!available || id !in listOf(Switches.GAME, Switches.DUAL, Switches.WEAR, Switches.BASS, Switches.SPATIAL)) return false
        val ack = request(Command.SET_SWITCH, bytes(id, if (on) 1 else 0))
        if (ack?.ok != true) return false
        if (id == Switches.GAME) delay(1100)
        val data = read(Command.SWITCHES, Switches.query()) ?: return false
        applySwitches(data)
        if (id == Switches.DUAL) read(Command.PEERS)?.let { list -> status.update { it.paired(list) } }
        return Reports.pairs(data)[id] == if (on) 1 else 0
    }

    @Synchronized
    private fun applyBass(data: ByteArray) {
        if (data.size != 3 || data[0].toInt() !in -8..-5 || data[1].toInt() != 5) return
        val range = data[0].toInt()..data[1].toInt()
        if (data[2].toInt() !in range) return
        bassRange = range
        bassLevel = data[2].toInt()
        publishBass()
    }

    private fun publishBass() {
        val on = features[Switches.BASS] ?: return
        status.update { it.copy(bassRange = bassRange, bass = if (on) bassLevel else null) }
    }

    suspend fun setBass(level: Int?): Boolean {
        val range = state.bassRange ?: return false
        if (level == null) return toggle(Switches.BASS, false)
        if (level !in range) return false
        if (state.bass == null && !toggle(Switches.BASS, true)) return false
        val ack = request(Command.SET_BASS, bytes(range.first, range.last, level))
        if (ack?.ok != true) return false
        val read = read(Command.BASS) ?: return false
        applyBass(read)
        return read.size == 3 && state.bass == level
    }

    private fun applyPreset(data: ByteArray) {
        if (data.size == 1) status.update { it.copy(preset = data.u(0), presets = Reports.presets) }
    }

    suspend fun setPreset(id: Int, customOutput: Boolean = false): Boolean {
        if (!customOutput && id !in state.presets) return false
        if (request(Command.SET_PRESET, bytes(id))?.ok != true) return false
        val result = read(Command.PRESET) ?: return false
        applyPreset(result)
        return state.preset == id && result.size == 1
    }

    private fun applyCustom(data: ByteArray) {
        val parsed = Reports.custom(data) ?: return
        val ours = parsed.singleOrNull { it.name == Reports.PROFILE }
        status.update { it.copy(
            eq = ours?.gains ?: List(6) { 0 },
            canEq = ours != null || parsed.size < 3
        ) }
    }

    suspend fun setEq(gains: List<Int>): Boolean {
        if (!state.canEq) return false
        val existing = Reports.custom(read(Command.CUSTOM) ?: return false) ?: return false
        val payload = Reports.saveEq(gains, existing)
        if (request(Command.SAVE_CUSTOM, payload)?.ok != true) return false
        val result = read(Command.CUSTOM) ?: return false
        applyCustom(result)
        val actual = Reports.custom(result)?.singleOrNull { it.name == Reports.PROFILE } ?: return false
        return gains == actual.gains && setPreset(actual.id, true)
    }

    private fun applyPrompt(data: ByteArray) {
        if (data.size == 1 && data.u(0) in 1..10) status.update { it.copy(prompt = data.u(0)) }
    }

    suspend fun setPrompt(level: Int): Boolean {
        if (state.prompt == null || level !in 1..10) return false
        if (request(Command.SET_PROMPT, bytes(level))?.ok != true) return false
        val data = read(Command.PROMPT) ?: return false
        applyPrompt(data)
        return status.value.prompt == level && data.size == 1
    }

    suspend fun find(on: Boolean): Boolean {
        if (!state.canFind || (on && (state.left.wear != Wear.OUT || state.right.wear != Wear.OUT))) return false
        val ack = request(Command.FIND, bytes(if (on) 1 else 0))
        if (ack?.ok != true) return false
        status.update { it.copy(ringing = on) }
        return true
    }

    suspend fun fitTest(on: Boolean): Boolean {
        if (!state.canFit || (on && (state.left.wear != Wear.IN_EAR || state.right.wear != Wear.IN_EAR))) return false
        if (on) status.update { it.copy(fit = "Measuring…", testingFit = true) }
        val ack = request(Command.FIT, bytes(if (on) 1 else 0))
        if (!on || ack?.ok != true) status.update {
            if (it.testingFit) it.copy(fit = null, testingFit = false) else it
        }
        return ack?.ok == true
    }
}
