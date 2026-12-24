package dev.openmelody.transport

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import android.os.Build
import dev.openmelody.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal interface Link {
    val mode: Mode
    suspend fun open()
    suspend fun read(): ByteArray
    suspend fun write(bytes: ByteArray)
    fun close()
}

/** Blocking Bluetooth reads and connect cannot rely on thread interruption.
 * Cancel/timeout closes the underlying descriptor even if a worker is blocked. */
private suspend fun <T> BluetoothSocket.watch(action: () -> T): T =
    suspendCancellableCoroutine { result ->
        result.invokeOnCancellation { runCatching { close() } }
        Dispatchers.IO.dispatch(EmptyCoroutineContext) {
            try {
                val value = action()
                result.resume(value)
            } catch (failure: Exception) {
                result.resumeWithException(failure)
            }
        }
    }

@SuppressLint("MissingPermission") // The application requests Nearby devices before entering this path.
internal class ClassicLink(private val device: BluetoothDevice, private val trace: Trace) : Link {
    override val mode = Mode.CLASSIC
    @Volatile private var socket: BluetoothSocket? = null

    override suspend fun open() {
        val advertised = device.uuids?.map { it.uuid }?.toSet()
        val creators = buildList<() -> BluetoothSocket> {
            Services.classicOrder(advertised).forEach { id ->
                add { device.createRfcommSocketToServiceRecord(id) }
                add { device.createInsecureRfcommSocketToServiceRecord(id) }
            }
            add { channelSocket() }
        }
        for ((i, makeSocket) in creators.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (i > 0) delay((150L * i).coerceAtMost(700L))
            trace.note("Classic · socket " + (i + 1) + "/" + creators.size)
            try {
                val candidate = makeSocket()
                socket = candidate
                val success = withTimeoutOrNull(12_000) {
                    candidate.watch { candidate.connect() }
                    candidate.isConnected
                }
                if (success == true) return
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                throw e
            } catch (_: Exception) {
                // EBUSY, ECONNREFUSED and hidden API denial all have a safe fallback.
            }
            close()
        }
        throw IOException("Classic unavailable")
    }

    @SuppressLint("PrivateApi", "BlockedPrivateApi", "SoonBlockedPrivateApi", "DiscouragedPrivateApi")
    private fun channelSocket(): BluetoothSocket {
        val method = BluetoothDevice::class.java.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
        return method.invoke(device, Services.CHANNEL) as BluetoothSocket
    }

    override suspend fun read(): ByteArray {
        val s = socket ?: throw IOException()
        return s.watch {
            val buf = ByteArray(1024)
            val count = s.inputStream.read(buf)
            if (count <= 0) throw IOException("Classic link closed")
            buf.copyOf(count)
        }
    }

    override suspend fun write(bytes: ByteArray) {
        val s = socket ?: throw IOException()
        if (withTimeoutOrNull(5000) { s.watch { s.outputStream.write(bytes) } } == null) {
            throw IOException("Classic send timeout")
        }
    }

    override fun close() {
        val old = socket
        socket = null
        runCatching { old?.close() }
    }
}

@Suppress("DEPRECATION")
@SuppressLint("MissingPermission")
internal class GattLink(private val context: Context, private val device: BluetoothDevice) : Link {
    override val mode = Mode.BLE
    private val ready = CompletableDeferred<BluetoothGattCharacteristic>()
    private val stream = Channel<ByteArray>(128)
    @Volatile private var gatt: BluetoothGatt? = null
    private lateinit var sender: BluetoothGattCharacteristic

    private fun failed() {
        val cause = IOException("OPOv1 service or notification channel unavailable")
        ready.completeExceptionally(cause)
        stream.close(cause)
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                failed()
            } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                if (!runCatching { g.discoverServices() }.getOrDefault(false)) failed()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) return failed()
            try {
                val service = g.getService(Services.PRIMARY) ?: return failed()
                val send = service.getCharacteristic(Services.WRITE) ?: return failed()
                if (send.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE == 0) return failed()
                val notify = service.getCharacteristic(Services.NOTIFY) ?: return failed()
                val descriptor = notify.getDescriptor(Services.CCCD) ?: return failed()
                if (!g.setCharacteristicNotification(notify, true)) return failed()
                val enabled = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                val queued = if (Build.VERSION.SDK_INT >= 33) {
                    g.writeDescriptor(descriptor, enabled) == BluetoothStatusCodes.SUCCESS
                } else {
                    descriptor.value = enabled
                    g.writeDescriptor(descriptor)
                }
                if (!queued) failed()
            } catch (_: Exception) { failed() }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, desc: BluetoothGattDescriptor, status: Int) {
            if (desc.uuid != Services.CCCD || desc.characteristic.uuid != Services.NOTIFY) return
            if (status != BluetoothGatt.GATT_SUCCESS) return failed()
            val send = g.getService(Services.PRIMARY)?.getCharacteristic(Services.WRITE) ?: return failed()
            ready.complete(send)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            if (c.uuid == Services.NOTIFY && stream.trySend(value.copyOf()).isFailure) failed()
        }

        @Deprecated("API 28–32")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33 && c.uuid == Services.NOTIFY) {
                val value = c.value ?: return
                if (stream.trySend(value.copyOf()).isFailure) failed()
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) failed()
        }
    }

    override suspend fun open() {
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE) ?: throw IOException()
        sender = withTimeoutOrNull(15_000) { ready.await() } ?: throw IOException("GATT timeout")
    }

    override suspend fun read() = stream.receive()

    override suspend fun write(bytes: ByteArray) {
        val g = gatt ?: throw IOException()
        val type = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        val ok = if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(sender, bytes, type) == BluetoothStatusCodes.SUCCESS
        } else {
            sender.writeType = type
            sender.value = bytes
            g.writeCharacteristic(sender)
        }
        if (!ok) throw IOException("GATT queue unavailable")
    }

    override fun close() {
        stream.close()
        ready.cancel()
        val old = gatt
        gatt = null
        runCatching { old?.disconnect() }
        runCatching { old?.close() }
    }
}
