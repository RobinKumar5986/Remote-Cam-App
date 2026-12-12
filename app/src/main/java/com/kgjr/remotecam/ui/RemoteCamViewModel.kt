package com.kgjr.remotecam.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kgjr.remotecam.core.model.DeviceState
import com.kgjr.remotecam.core.model.PicturePreset
import com.kgjr.remotecam.core.model.PictureSettings
import com.kgjr.remotecam.core.model.LatencyMode
import com.kgjr.remotecam.core.model.QualityChoice
import com.kgjr.remotecam.core.model.ScannedDevice
import com.kgjr.remotecam.core.model.WifiStatus
import com.kgjr.remotecam.core.protocol.RemoteCamProtocol
import com.kgjr.remotecam.core.protocol.StreamSettings
import com.kgjr.remotecam.data.ble.BleDeviceClient
import com.kgjr.remotecam.data.ble.BleLink
import com.kgjr.remotecam.data.ble.BleScanner
import com.kgjr.remotecam.data.p2p.RemoteStreamClient
import com.kgjr.remotecam.data.settings.ViewerSettingsStore
import com.kgjr.remotecam.data.stream.AdaptiveQuality
import com.kgjr.remotecam.data.stream.LinkStats
import com.kgjr.remotecam.data.stream.StreamClient
import com.kgjr.remotecam.data.stream.StreamStatus
import com.kgjr.remotecam.data.wifi.PhoneWifiProvider
import com.kgjr.remotecam.data.wifi.WifiLowLatencyLock
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class RemoteCamViewModel(app: Application) : AndroidViewModel(app) {

    private val scanner = BleScanner(app)
    private val ble = BleDeviceClient(app)
    private val phoneWifi = PhoneWifiProvider(app)
    private val stream = StreamClient()
    private val remote = RemoteStreamClient(app)
    private val wifiLock = WifiLowLatencyLock(app)
    private val viewerSettings = ViewerSettingsStore(app)

    private val _ui = MutableStateFlow(
        RemoteCamUiState(
            quality = viewerSettings.loadQuality(),
            latency = viewerSettings.loadLatency(),
            picturePreset = viewerSettings.loadPreset(),
            picture = viewerSettings.loadPicture(),
            lastDeviceAddress = viewerSettings.loadLastDevice()?.address,
        )
    )
    val ui: StateFlow<RemoteCamUiState> = _ui.asStateFlow()

    val frame: StateFlow<Bitmap?> = combine(stream.frame, remote.frame, remote.status) { local, far, remoteStatus ->
        if (remoteStatus is StreamStatus.Idle) local else far
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val abr = AdaptiveQuality()
    private var scanJob: Job? = null
    private var pausedDevice: ScannedDevice? = null
    private var autoConnectAddress: String? = viewerSettings.loadLastDevice()?.address

    init {
        configureQuality(_ui.value.quality)
        applyLatency(_ui.value.latency)
        viewModelScope.launch {
            ble.link.collect { link ->
                _ui.update { it.copy(bleLink = link) }
                if (link == BleLink.Ready) _ui.value.selected?.let(::rememberDevice)
            }
        }
        viewModelScope.launch { ble.deviceState.collect { onDeviceState(it) } }
        viewModelScope.launch {
            combine(stream.status, remote.status) { local, far -> local to far }.collect { (local, far) ->
                val remoteActive = far !is StreamStatus.Idle
                _ui.update { it.copy(stream = if (remoteActive) far else local, remoteActive = remoteActive) }
                wifiLock.setHeld(_ui.value.wantsVideo)
            }
        }
        viewModelScope.launch {
            combine(stream.stats, remote.stats, remote.status) { local, far, remoteStatus ->
                if (remoteStatus is StreamStatus.Idle) local else far
            }.collect { onLinkStats(it) }
        }
        viewModelScope.launch { ble.p2pInfo.collect { info -> if (info != null) _ui.update { it.copy(cameraP2p = info) } } }
        viewModelScope.launch { remote.phase.collect { phase -> _ui.update { it.copy(remotePhase = phase) } } }
        viewModelScope.launch { remote.localEndpoint.collect { ep -> _ui.update { it.copy(phoneEndpoint = ep) } } }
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
        remote.close("app in background")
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
        remote.close("user disconnected")
        ble.disconnect()
        _ui.update { it.copy(selected = null, device = null, editingWifi = false, notice = null) }
        startScan()
    }

    fun onSsidChange(value: String) = _ui.update { it.copy(ssid = value, notice = null) }

    fun onPasswordChange(value: String) = _ui.update { it.copy(password = value, notice = null) }

    fun refreshPhoneWifi() {
        _ui.update { it.copy(refreshingWifi = true, notice = null) }
        viewModelScope.launch {
            val wifi = phoneWifi.current()
            _ui.update {
                it.copy(
                    refreshingWifi = false,
                    phoneWifi = wifi,
                    ssid = wifi?.ssid ?: it.ssid,
                    notice = if (wifi == null) "Couldn't read this phone's WiFi name. Connect to WiFi and turn on Location." else null,
                )
            }
        }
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

    fun resetCamera() {
        viewModelScope.launch {
            if (!ble.send(RemoteCamProtocol.Ble.cameraReset())) {
                _ui.update { it.copy(notice = "Couldn't reach the camera over Bluetooth.") }
            }
        }
    }

    fun rebootCamera() {
        stream.close("camera rebooting")
        remote.close("camera rebooting")
        viewModelScope.launch { ble.send(RemoteCamProtocol.Ble.reboot()) }
    }

    fun forgetWifi() {
        stream.close()
        viewModelScope.launch { ble.send(RemoteCamProtocol.Ble.forget()) }
    }

    fun setUseMobileData(enabled: Boolean) = _ui.update { it.copy(useMobileData = enabled) }

    fun connectRemote() {
        val device = _ui.value.device ?: return
        viewModelScope.launch {
            stream.disconnect("switching to remote link")
            val local = remote.prepare(_ui.value.useMobileData) ?: return@launch
            val camera = _ui.value.cameraP2p
            if (camera == null || !camera.isKnown) {
                remote.fail("The camera hasn't found its public address yet. Wait a few seconds and try again.")
                return@launch
            }
            if (!ble.send(RemoteCamProtocol.Ble.p2p(local.host, local.port))) {
                remote.fail("Couldn't send this phone's address to the camera over Bluetooth.")
                return@launch
            }
            remote.connect(camera.host, camera.port, device.token)
        }
    }

    fun disconnectRemote() {
        remote.close("user closed remote link")
        if (_ui.value.bleLink == BleLink.Ready) viewModelScope.launch { ble.send(RemoteCamProtocol.Ble.p2pStop()) }
    }

    fun startStream() {
        if (remote.isActive && _ui.value.stream is StreamStatus.Error) remote.close("retrying locally")
        abr.onStreamStarted()
        if (remote.isActive) {
            remote.start(abr.settings)
            return
        }
        val device = _ui.value.device ?: return
        if (!device.isReachable) return
        val settings = abr.settings
        if (stream.isConnected) {
            stream.start(settings)
        } else {
            stream.connect(device.ip, device.port, device.token, startWith = settings)
        }
    }

    fun stopStream() {
        if (remote.isActive) {
            remote.stop()
            return
        }
        if (_ui.value.stream is StreamStatus.Reconnecting) stream.close("stopped by user") else stream.stop()
        viewModelScope.launch {
            delay(BLE_RESUME_DELAY_MS)
            if (_ui.value.bleLink != BleLink.Ready && !_ui.value.wantsVideo) reconnectBle()
        }
    }

    fun setQuality(choice: QualityChoice) {
        viewerSettings.saveQuality(choice)
        _ui.update { it.copy(quality = choice) }
        configureQuality(choice)
        if (_ui.value.isStreaming) pushSettings(abr.settings)
    }

    fun setLatency(mode: LatencyMode) {
        viewerSettings.saveLatency(mode)
        _ui.update { it.copy(latency = mode) }
        applyLatency(mode)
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
        setQuality(QualityChoice.Auto)
        setLatency(LatencyMode.Balanced)
        applyPicturePreset(PicturePreset.Default)
    }

    private fun configureQuality(choice: QualityChoice) {
        val fixed = choice.fixedLevel
        if (fixed == null) abr.useAuto() else abr.useFixed(fixed)
        _ui.update { it.copy(activeLevel = abr.level.label) }
    }

    private fun applyLatency(mode: LatencyMode) {
        stream.setLatency(mode)
        remote.setLatency(mode)
    }

    private fun pushSettings(settings: StreamSettings) {
        if (remote.isActive) remote.start(settings) else stream.start(settings)
        _ui.update { it.copy(activeLevel = abr.level.label) }
    }

    private fun onLinkStats(stats: LinkStats) {
        _ui.update { it.copy(link = stats, fps = stats.shownFps) }
        if (!_ui.value.isStreaming) return
        abr.onStats(stats)?.let(::pushSettings)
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
        if (tokenChanged) {
            stream.close("camera rebooted")
            remote.close("camera rebooted")
        }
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
        remote.release()
        ble.release()
    }

    private companion object {
        const val SCAN_DURATION_MS = 15_000L
        const val BLE_RESUME_DELAY_MS = 2_000L
    }
}
