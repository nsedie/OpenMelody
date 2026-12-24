package dev.openmelody

import dev.openmelody.protocol.*
import dev.openmelody.transport.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

internal fun startupMode(saved: String?) =
    Mode.entries.firstOrNull { it.name == saved && it != Mode.MOCK } ?: Mode.CLASSIC

// Never silently replace a remembered pair with another person's earbuds.
internal fun startupAddress(saved: String?, addresses: List<String>) =
    if (saved == null) addresses.singleOrNull() else addresses.find { it == saved }

/** No Bluetooth permission or selected device yet. Never expose simulated readings here. */
internal class WaitingForDevice(mode: Mode) : BudsTransport {
    override val state = MutableStateFlow(BudsState(mode = mode))
    override val gestures = MutableSharedFlow<Key>()
    override val log = MutableStateFlow(emptyList<String>())
    override suspend fun connect() = error("Select paired earbuds first")
    override suspend fun disconnect() = Unit
    override suspend fun refresh() = Unit
    override suspend fun readGestures() = emptyMap<Key,Action>()
    override suspend fun writeGesture(key: Key, action: Action) = false
    override suspend fun setAnc(mode: Anc) = false
    override suspend fun setGame(on: Boolean) = false
    override suspend fun setDual(on: Boolean) = false
    override suspend fun setWearDetection(on: Boolean) = false
    override suspend fun setBass(level: Int?) = false
    override suspend fun setEq(gains: List<Int>) = false
    override suspend fun setPreset(id: Int) = false
    override suspend fun setSpatial(on: Boolean) = false
    override suspend fun setPrompt(level: Int) = false
    override suspend fun find(on: Boolean) = false
    override suspend fun fitTest(on: Boolean) = false
    override suspend fun setPeer(index: Int, connect: Boolean) = false
}
