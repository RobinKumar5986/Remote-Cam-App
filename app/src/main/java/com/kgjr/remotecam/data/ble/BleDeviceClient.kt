package com.kgjr.remotecam.data.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import com.kgjr.remotecam.core.model.DeviceState
import com.kgjr.remotecam.core.protocol.RemoteCamProtocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

sealed interface BleLink {
    data object Disconnected : BleLink
    data object Connecting : BleLink
    data object Ready : BleLink
    data class Failed(val reason: String) : BleLink
}

@SuppressLint("MissingPermission")
class BleDeviceClient(private val context: Context) {

    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val opMutex = Mutex()

    private val _link = MutableStateFlow<BleLink>(BleLink.Disconnected)
    val link: StateFlow<BleLink> = _link.asStateFlow()

    private val _deviceState = MutableStateFlow<DeviceState?>(null)
    val deviceState: StateFlow<DeviceState?> = _deviceState.asStateFlow()

    private var gatt: BluetoothGatt? = null
    private var commandChar: BluetoothGattCharacteristic? = null
    private var pendingOp: CompletableDeferred<Boolean>? = null

    fun connect(address: String) {
        disconnect()
        val device = adapter?.getRemoteDevice(address) ?: run {
            _link.value = BleLink.Failed("Bluetooth unavailable")
            return
        }
        _link.value = BleLink.Connecting
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
    }

    fun disconnect() {
        pendingOp?.complete(false)
        gatt?.let {
            it.disconnect()
            it.close()
        }
        gatt = null
        commandChar = null
        _deviceState.value = null
        _link.value = BleLink.Disconnected
    }

    suspend fun send(json: String): Boolean {
        val g = gatt ?: return false
        val characteristic = commandChar ?: return false
        val bytes = json.toByteArray(Charsets.UTF_8)
        return awaitOp {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(
                    characteristic, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                ) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                @Suppress("DEPRECATION")
                characteristic.value = bytes
                @Suppress("DEPRECATION")
                g.writeCharacteristic(characteristic)
            }
        }
    }

    fun release() {
        disconnect()
        scope.cancel()
    }

    private suspend fun awaitOp(start: () -> Boolean): Boolean = opMutex.withLock {
        val op = CompletableDeferred<Boolean>()
        pendingOp = op
        if (!start()) {
            pendingOp = null
            return@withLock false
        }
        val result = withTimeoutOrNull(OP_TIMEOUT_MS) { op.await() } ?: false
        pendingOp = null
        result
    }

    private fun completeOp(success: Boolean) {
        pendingOp?.complete(success)
    }

    private suspend fun setUp(g: BluetoothGatt) {
        awaitOp { g.requestMtu(RemoteCamProtocol.BLE_MTU) }

        if (!awaitOp { g.discoverServices() }) return fail("Service discovery failed")
        val service = g.getService(RemoteCamProtocol.SERVICE_UUID) ?: return fail("Not a RemoteCam device")
        val stateChar = service.getCharacteristic(RemoteCamProtocol.STATE_UUID) ?: return fail("State characteristic missing")
        commandChar = service.getCharacteristic(RemoteCamProtocol.COMMAND_UUID) ?: return fail("Command characteristic missing")

        g.setCharacteristicNotification(stateChar, true)
        val cccd = stateChar.getDescriptor(RemoteCamProtocol.CCCD_UUID) ?: return fail("Notify descriptor missing")
        val enable = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        val subscribed = awaitOp {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(cccd, enable) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                cccd.value = enable
                @Suppress("DEPRECATION")
                g.writeDescriptor(cccd)
            }
        }
        if (!subscribed) return fail("Could not subscribe to device state")

        awaitOp { g.readCharacteristic(stateChar) }
        _link.value = BleLink.Ready
    }

    private fun fail(reason: String) {
        disconnect()
        _link.value = BleLink.Failed(reason)
    }

    private fun onStateBytes(characteristic: BluetoothGattCharacteristic, value: ByteArray) {
        if (characteristic.uuid != RemoteCamProtocol.STATE_UUID) return
        DeviceState.parse(value.toString(Charsets.UTF_8))?.let { _deviceState.value = it }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g != gatt) return
            when {
                newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS ->
                    scope.launch { setUp(g) }

                newState == BluetoothProfile.STATE_DISCONNECTED -> {
                    val wasReady = _link.value == BleLink.Ready
                    disconnect()
                    _link.value = if (wasReady) BleLink.Failed("Device disconnected") else BleLink.Failed("Could not connect")
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            completeOp(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            completeOp(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            completeOp(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            completeOp(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int,
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS) onStateBytes(characteristic, value)
            completeOp(status == BluetoothGatt.GATT_SUCCESS)
        }

        @Deprecated("Used below API 33")
        override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            @Suppress("DEPRECATION")
            if (status == BluetoothGatt.GATT_SUCCESS) onStateBytes(characteristic, characteristic.value ?: ByteArray(0))
            completeOp(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray,
        ) {
            onStateBytes(characteristic, value)
        }

        @Deprecated("Used below API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            @Suppress("DEPRECATION")
            onStateBytes(characteristic, characteristic.value ?: ByteArray(0))
        }
    }

    private companion object {
        const val OP_TIMEOUT_MS = 5_000L
    }
}
