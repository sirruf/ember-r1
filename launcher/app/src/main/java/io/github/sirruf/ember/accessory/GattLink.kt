package io.github.sirruf.ember.accessory

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * One BLE link to an accessory. Android runs one GATT operation at a time, so [read], [write], [notify] and
 * [mtu] wait for each other; each gives up after a few seconds. [onReady] runs after every (re)connection, once
 * the services are known; [onNotify] gets notifications.
 */
@SuppressLint("MissingPermission")
class GattLink(
    private val app: Context,
    private val device: BluetoothDevice,
    private val scope: CoroutineScope,
    private val onLink: (AccLink) -> Unit,
    private val onNotify: (UUID, ByteArray) -> Unit,
    private val onReady: suspend GattLink.() -> Unit,
) {
    private var gatt: BluetoothGatt? = null
    private val lock = Mutex()
    private var pending: CompletableDeferred<Any?>? = null
    private var session: Job? = null
    private var closed = false
    val address: String get() = device.address

    fun open() {
        closed = false
        onLink(AccLink.Connecting)
        gatt = device.connectGatt(app, true, cb, BluetoothDevice.TRANSPORT_LE)
        if (gatt == null) onLink(AccLink.Off)
    }

    fun close() {
        closed = true
        session?.cancel()
        gatt?.let { runCatching { it.disconnect(); it.close() } }
        gatt = null
        pending?.complete(null)
        onLink(AccLink.Off)
    }

    private suspend fun op(start: (BluetoothGatt) -> Boolean): Any? = lock.withLock {
        val g = gatt ?: return null
        val d = CompletableDeferred<Any?>()
        pending = d
        if (!runCatching { start(g) }.getOrDefault(false)) { pending = null; return null }
        withTimeoutOrNull(OP_MS) { d.await() }.also { pending = null }
    }

    private fun ch(service: UUID, c: UUID): BluetoothGattCharacteristic? = gatt?.getService(service)?.getCharacteristic(c)
    fun has(service: UUID): Boolean = gatt?.getService(service) != null

    suspend fun mtu(n: Int): Int? = op { it.requestMtu(n) } as? Int
    suspend fun read(service: UUID, c: UUID): ByteArray? { val x = ch(service, c) ?: return null; return op { it.readCharacteristic(x) } as? ByteArray }
    suspend fun write(service: UUID, c: UUID, v: ByteArray): Boolean {
        val x = ch(service, c) ?: return false
        return op { it.writeCharacteristic(x, v, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothGatt.GATT_SUCCESS } == true
    }
    suspend fun notify(service: UUID, c: UUID): Boolean {
        val x = ch(service, c) ?: return false
        val g = gatt ?: return false
        if (!g.setCharacteristicNotification(x, true)) return false
        val desc = x.getDescriptor(CCCD) ?: return false
        // Indications when that is all it offers (Flipper's serial RX), notifications otherwise.
        val v = if (x.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0 && x.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0)
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        return op { it.writeDescriptor(desc, v) == BluetoothGatt.GATT_SUCCESS } == true
    }

    /** Characteristic → its properties, for a service (to log what a device offers). */
    fun props(service: UUID): Map<UUID, Int> = gatt?.getService(service)?.characteristics?.associate { it.uuid to it.properties }.orEmpty()

    private val cb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            Log.i(TAG, "${device.address} state $newState status $status")
            if (g !== gatt) return
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                onLink(AccLink.Connecting)
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                session?.cancel()
                pending?.complete(null)
                if (!closed) {
                    onLink(AccLink.Connecting)
                    // autoConnect brings it back when in range; after an error ask again.
                    scope.launch { delay(5_000); if (!closed && gatt === g) runCatching { g.connect() } }
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g !== gatt) return
            session?.cancel()
            session = scope.launch {
                runCatching { onReady() }.onFailure { if (it !is kotlinx.coroutines.CancellationException) Log.w(TAG, "session ${device.address}", it) }
            }
            onLink(AccLink.On)
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { pending?.complete(mtu) }
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            pending?.complete(if (status == BluetoothGatt.GATT_SUCCESS) value else null)
        }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { pending?.complete(status == BluetoothGatt.GATT_SUCCESS) }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { pending?.complete(status == BluetoothGatt.GATT_SUCCESS) }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) { onNotify(c.uuid, value) }
    }

    companion object {
        private const val TAG = "EmberGatt"
        private const val OP_MS = 6_000L
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        val BATTERY_SERVICE: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
        val BATTERY_LEVEL: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
    }
}
