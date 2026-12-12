package com.kgjr.remotecam.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kgjr.remotecam.core.model.DeviceState
import com.kgjr.remotecam.core.model.PicturePreset
import com.kgjr.remotecam.core.model.PictureSettings
import com.kgjr.remotecam.core.model.StreamProfile
import com.kgjr.remotecam.core.model.ScannedDevice
import com.kgjr.remotecam.core.model.WifiStatus
import com.kgjr.remotecam.core.protocol.RemoteCamProtocol
import com.kgjr.remotecam.data.ble.BleDeviceClient
import com.kgjr.remotecam.data.ble.BleLink
import com.kgjr.remotecam.data.ble.BleScanner
import com.kgjr.remotecam.data.settings.ViewerSettingsStore
import com.kgjr.remotecam.data.stream.StreamClient
import com.kgjr.remotecam.data.stream.StreamStatus
import com.kgjr.remotecam.data.wifi.PhoneWifiProvider
import com.kgjr.remotecam.data.wifi.WifiLowLatencyLock
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class RemoteCamViewModel(app: Application) : AndroidViewModel(app) {

    private val scanner = BleScanner(app)
    private val ble = BleDeviceClient(app)
    private val phoneWifi = PhoneWifiProvider(app)
    private val stream = StreamClient()
    private val wifiLock = WifiLowLatencyLock(app)
    private val viewerSettings = ViewerSettingsStore(app)

    private val _ui = MutableStateFlow(
        RemoteCamUiState(
            profile = viewerSettings.loadProfile(),
            picturePreset = viewerSettings.loadPreset(),
            picture = viewerSettings.loadPicture(),
            lastDeviceAddress = viewerSettings.loadLastDevice()?.address,
        )
    )
    val ui: StateFlow<RemoteCamUiState> = _ui.asStateFlow()

    val frame: StateFlow<Bitmap?> = stream.frame

    private var scanJob: Job? = null
    private var pausedDevice: ScannedDevice? = null
    private var autoConnectAddress: String? = viewerSettings.loadLastDevice()?.address

    init {
        viewModelScope.launch {
            ble.link.collect { link ->
                _ui.update { it.copy(bleLink = link) }
                if (link == BleLink.Ready) _ui.value.selected?.let(::rememberDevice)
            }
        }
        viewModelScope.launch { ble.deviceState.collect { onDeviceState(it) } }
        viewModelScope.launch {
            stream.status.collect { status ->
                _ui.update { it.copy(stream = status) }
                wifiLock.setHeld(_ui.value.wantsVideo)
            }
        }
        viewModelScope.launch { stream.measuredFps.collect { fps -> _ui.update { it.copy(fps = fps) } } }
    }

    fun onAppForeground() {
        refreshBluetooth()
        if (!scanner.isBluetoothOn) return
        if (_ui.value.selected != null || _ui.value.scanning) return

        val target = pausedDevice ?: scanner.connectedCameras().firstOrNull()
        pausedDevice = null
        if (target != null) selectDevice(target) else startScan()
    }

    fun onAppBackground() {
        val current = _ui.value.selected
        if (current != null && _ui.value.bleLink != BleLink.Disconnected) pausedDevice = current
        stopScan()
        stream.disconnect("app in background")
        ble.disconnect()
        _ui.update {
            it.copy(selected = null, device = null, editingWifi = false, sendingWifi = false, notice = null)
        }
    }

    fun refreshBluetooth() {
        _ui.update { it.copy(bluetoothOn = scanner.isBluetoothOn) }
    }

    fun startScan() {
        refreshBluetooth()
        if (!scanner.isBluetoothOn) return
        scanJob?.cancel()
        _ui.update { it.copy(scanning = true, scanError = null, devices = emptyList()) }
        scanJob = viewModelScope.launch {
            try {
                withTimeoutOrNull(SCAN_DURATION_MS) {
                    scanner.scan()
                        .catch { e -> _ui.update { it.copy(scanError = e.message) } }
                        .collect { onDeviceFound(it) }
                }
            } finally {
                _ui.update { it.copy(scanning = false) }
            }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        _ui.update { it.copy(scanning = false) }
    }

    fun selectDevice(device: ScannedDevice) {
        stopScan()
        _ui.update {
            it.copy(selected = device, device = null, editingWifi = false, notice = null, password = "")
        }
        ble.connect(device.address)
        prefillWifi()
    }

    fun retryDevice() {
        _ui.value.selected?.let { selectDevice(it) }
    }

    fun reconnectBle() {
        _ui.value.selected?.let { ble.connect(it.address) }
    }

    fun leaveDevice() {
        autoConnectAddress = null
        pausedDevice = null
        stream.disconnect("user disconnected")
        ble.disconnect()
        _ui.update { it.copy(selected = null, device = null, editingWifi = false, notice = null) }
        startScan()
    }

    fun onSsidChange(value: String) = _ui.update { it.copy(ssid = value, notice = null) }

    fun onPasswordChange(value: String) = _ui.update { it.copy(password = value, notice = null) }

    fun usePhoneWifi() {
        _ui.value.phoneWifi?.let { wifi -> _ui.update { it.copy(ssid = wifi.ssid) } }
    }

    fun editWifi() {
        _ui.update { it.copy(editingWifi = true, notice = null) }
        prefillWifi()
    }

    fun cancelEditWifi() = _ui.update { it.copy(editingWifi = false, notice = null) }

    fun sendWifi() {
        val state = _ui.value
        if (!state.canSendWifi) return
        _ui.update { it.copy(sendingWifi = true, notice = null) }
        viewModelScope.launch {
            stream.close()
            val sent = ble.send(RemoteCamProtocol.Ble.wifi(state.ssid.trim(), state.password))
            _ui.update {
                if (sent) it.copy(sendingWifi = false, editingWifi = false)
                else it.copy(sendingWifi = false, notice = "Couldn't send WiFi details. Move closer and try again.")
            }
        }
    }

    fun forgetWifi() {
        stream.close()
        viewModelScope.launch { ble.send(RemoteCamProtocol.Ble.forget()) }
    }

    fun startStream() {
        val device = _ui.value.device ?: return
        if (!device.isReachable) return
        val settings = _ui.value.profile.settings
        if (stream.isConnected) {
            stream.start(settings)
        } else {
            stream.connect(device.ip, device.port, device.token, startWith = settings)
        }
    }

    fun stopStream() {
        if (_ui.value.stream is StreamStatus.Reconnecting) stream.close("stopped by user") else stream.stop()
        viewModelScope.launch {
            delay(BLE_RESUME_DELAY_MS)
            if (_ui.value.bleLink != BleLink.Ready && !_ui.value.wantsVideo) reconnectBle()
        }
    }

    fun setProfile(profile: StreamProfile) {
        if (profile == _ui.value.profile) return
        viewerSettings.saveProfile(profile)
        _ui.update { it.copy(profile = profile) }
        if (_ui.value.isStreaming) stream.start(profile.settings)
    }

    fun applyPicturePreset(preset: PicturePreset) {
        val settings = preset.settings ?: return
        _ui.update { it.copy(picturePreset = preset, picture = settings) }
        viewerSettings.savePicture(preset, settings)
    }

    fun setPicture(picture: PictureSettings) {
        _ui.update { it.copy(picturePreset = PicturePreset.Custom, picture = picture) }
        viewerSettings.savePicture(PicturePreset.Custom, picture)
    }

    fun resetAllSettings() {
        viewerSettings.clear()
        setProfile(StreamProfile.Balanced)
        applyPicturePreset(PicturePreset.Default)
    }

    private fun onDeviceFound(found: ScannedDevice) {
        if (found.address == autoConnectAddress && _ui.value.selected == null) {
            selectDevice(found)
            return
        }
        _ui.update { state ->
            val merged = (state.devices.filterNot { it.address == found.address } + found)
                .sortedByDescending { it.rssi }
            state.copy(devices = merged)
        }
    }

    private fun onDeviceState(next: DeviceState?) {
        if (next == null) return
        val previous = _ui.value.device
        _ui.update { it.copy(device = next) }
        val tokenChanged = previous != null && previous.token != next.token
        if (tokenChanged) stream.close("camera rebooted")
        else if (next.wifi != WifiStatus.Connected) stream.close("camera left WiFi")
    }

    private fun prefillWifi() {
        viewModelScope.launch {
            val wifi = phoneWifi.current()
            _ui.update { state ->
                state.copy(
                    phoneWifi = wifi,
                    ssid = if (state.ssid.isBlank() && wifi != null) wifi.ssid else state.ssid,
                )
            }
        }
    }

    private fun rememberDevice(device: ScannedDevice) {
        autoConnectAddress = device.address
        viewerSettings.saveLastDevice(device)
        _ui.update { it.copy(lastDeviceAddress = device.address) }
    }

    override fun onCleared() {
        wifiLock.setHeld(false)
        stream.release()
        ble.release()
    }

    private companion object {
        const val SCAN_DURATION_MS = 15_000L
        const val BLE_RESUME_DELAY_MS = 2_000L
    }
}
