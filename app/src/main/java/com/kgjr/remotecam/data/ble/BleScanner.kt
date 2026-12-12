package com.kgjr.remotecam.data.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import com.kgjr.remotecam.core.model.ScannedDevice
import com.kgjr.remotecam.core.protocol.RemoteCamProtocol
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

@SuppressLint("MissingPermission")
class BleScanner(context: Context) {

    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val adapter = manager?.adapter

    fun connectedCameras(): List<ScannedDevice> = runCatching {
        manager?.getConnectedDevices(BluetoothProfile.GATT).orEmpty()
            .filter { it.name?.startsWith(RemoteCamProtocol.DEVICE_NAME_PREFIX) == true }
            .map { ScannedDevice(it.address, it.name, 0) }
    }.getOrDefault(emptyList())

    val isBluetoothOn: Boolean
        get() = adapter?.isEnabled == true

    fun scan(): Flow<ScannedDevice> = callbackFlow {
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null) {
            close(IllegalStateException("Bluetooth is off"))
            return@callbackFlow
        }

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: result.device.name ?: return
                trySend(ScannedDevice(result.device.address, name, result.rssi))
            }

            override fun onScanFailed(errorCode: Int) {
                close(IllegalStateException("Scan failed ($errorCode)"))
            }
        }

        val filters = listOf(
            ScanFilter.Builder().setServiceUuid(ParcelUuid(RemoteCamProtocol.SERVICE_UUID)).build()
        )
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(filters, settings, callback)

        awaitClose { runCatching { scanner.stopScan(callback) } }
    }
}
