package com.kgjr.remotecam.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kgjr.remotecam.core.model.CameraProfile
import com.kgjr.remotecam.core.model.DeviceState
import com.kgjr.remotecam.core.model.LatencyMode
import com.kgjr.remotecam.core.model.PicturePreset
import com.kgjr.remotecam.core.model.PictureSettings
import com.kgjr.remotecam.core.model.QualityChoice
import com.kgjr.remotecam.core.model.SavedCamera
import com.kgjr.remotecam.core.model.ScannedDevice
import com.kgjr.remotecam.core.model.WifiStatus
import com.kgjr.remotecam.core.protocol.RemoteCamProtocol
import com.kgjr.remotecam.core.protocol.StreamSettings
import com.kgjr.remotecam.data.ble.BleDeviceClient
import com.kgjr.remotecam.data.ble.BleLink
import com.kgjr.remotecam.data.ble.BleScanner
import com.kgjr.remotecam.data.cloud.CloudLink
import com.kgjr.remotecam.data.cloud.CloudSignaling
import com.kgjr.remotecam.data.p2p.RemoteStreamClient
import com.kgjr.remotecam.data.settings.CameraStore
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
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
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
    private val cameraStore = CameraStore(app)
    private val cloud = CloudSignaling()

    private val _ui = MutableStateFlow(
        RemoteCamUiState(
            quality = viewerSettings.loadQuality(),
            latency = viewerSettings.loadLatency(),
            picturePreset = viewerSettings.loadPreset(),
            picture = viewerSettings.loadPicture(),
            lastDeviceAddress = viewerSettings.loadLastDevice()?.address,
            cameras = cameraStore.all(),
        )
    )
    val ui: StateFlow<RemoteCamUiState> = _ui.asStateFlow()

    val frame: StateFlow<Bitmap?> = combine(stream.frame, remote.frame, remote.status) { local, far, remoteStatus ->
        if (remoteStatus is StreamStatus.Idle) local else far
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val abr = AdaptiveQuality()
    private var scanJob: Job? = null
    private var pausedDevice: ScannedDevice? = null
    private var pausedRemote: SavedCamera? = null
    private var autoConnectAddress: String? = viewerSettings.loadLastDevice()?.address

    init {
        configureQuality(_ui.value.quality)
        applyLatency(_ui.value.latency)
        viewModelScope.launch {
            ble.link.collect { link ->
                _ui.update { it.copy(bleLink = link) }
                if (link == BleLink.Ready) {
                    _ui.value.selected?.let(::rememberDevice)
                    pairWithCamera()
                }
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
        viewModelScope.launch { remote.sessionId.collect { sid -> _ui.update { it.copy(ownSessionId = sid) } } }
        viewModelScope.launch { cloud.link.collect { link -> _ui.update { it.copy(cloudLink = link) } } }
        viewModelScope.launch { cloud.cameraOnline.collect { online -> _ui.update { it.copy(cameraOnline = online) } } }
        viewModelScope.launch {
            cloud.deviceState.collect { cloudState ->
                if (cloudState == null || _ui.value.bleLink == BleLink.Ready) return@collect
                // The broker copy has no LAN token; keep the one Bluetooth gave us so local video keeps working.
                val localToken = _ui.value.device?.token.orEmpty()
                onDeviceState(if (cloudState.token.isBlank()) cloudState.copy(token = localToken) else cloudState)
            }
        }
        viewModelScope.launch {
            cloud.p2pInfo.collect { info ->
                if (info != null && _ui.value.bleLink != BleLink.Ready) _ui.update { it.copy(cameraP2p = info) }
            }
        }
    }

    fun onAppForeground() {
        refreshBluetooth()
        pausedRemote?.let {
            pausedRemote = null
            openCamera(it)
            return
        }
        if (!scanner.isBluetoothOn) return
        if (_ui.value.selected != null || _ui.value.scanning) return

        val target = pausedDevice ?: scanner.connectedCameras().firstOrNull()
        pausedDevice = null
        if (target != null) selectDevice(target) else startScan()
    }

    fun onAppBackground() {
        val state = _ui.value
        when {
            state.selected == null -> Unit
            state.remoteOnly -> pausedRemote = state.activeCamera
            state.bleLink != BleLink.Disconnected -> pausedDevice = state.selected
        }
        stopScan()
        stream.disconnect("app in background")
        remote.close("app in background")
        ble.disconnect()
        cloud.stop()
        _ui.update { it.cleared() }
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
        val saved = savedFor(device)
        _ui.update {
            it.copy(
                selected = device, device = null, cameraP2p = null, remoteOnly = false, activeCamera = saved,
                pairing = if (saved != null) PairingStatus.Saved else PairingStatus.Idle,
                editingWifi = false, notice = null, password = "",
            )
        }
        ble.connect(device.address)
        if (saved != null) cloud.watch(saved) else cloud.stop()
        prefillWifi()
    }

    fun openCamera(camera: SavedCamera) {
        stopScan()
        ble.disconnect()
        cloud.stop()
        _ui.update {
            it.copy(
                selected = ScannedDevice(camera.bleAddress ?: camera.id, camera.id, 0), device = null, cameraP2p = null,
                remoteOnly = true, activeCamera = camera, pairing = PairingStatus.Saved, editingWifi = false, notice = null,
            )
        }
        cloud.watch(camera)
    }

    fun continueOverInternet() {
        _ui.value.activeCamera?.let(::openCamera)
    }

    fun forgetCamera(camera: SavedCamera) {
        val cameras = cameraStore.remove(camera.id)
        _ui.update { it.copy(cameras = cameras) }
        if (_ui.value.activeCamera?.id != camera.id) return
        if (_ui.value.remoteOnly) {
            leaveDevice()
        } else {
            cloud.stop()
            _ui.update { it.copy(activeCamera = null, pairing = PairingStatus.Idle) }
        }
    }

    fun saveForRemote() = pairWithCamera()

    fun resetRemoteAccess() {
        if (_ui.value.bleLink != BleLink.Ready) return
        val id = _ui.value.activeCamera?.id ?: _ui.value.selected?.name
        viewModelScope.launch {
            if (!ble.send(RemoteCamProtocol.Ble.unpair())) {
                _ui.update { it.copy(notice = "Couldn't reach the camera over Bluetooth.") }
                return@launch
            }
            cloud.stop()
            if (id != null) _ui.update { it.copy(cameras = cameraStore.remove(id), activeCamera = null) }
            delay(UNPAIR_SETTLE_MS)
            pairWithCamera()
        }
    }

    fun setSignalVia(via: SignalVia) = _ui.update { it.copy(signalVia = via) }

    fun retryDevice() {
        val state = _ui.value
        if (state.remoteOnly) state.activeCamera?.let(::openCamera) else state.selected?.let(::selectDevice)
    }

    fun reconnectBle() {
        if (_ui.value.remoteOnly) return
        _ui.value.selected?.let { ble.connect(it.address) }
    }

    fun leaveDevice() {
        autoConnectAddress = null
        pausedDevice = null
        pausedRemote = null
        stream.disconnect("user disconnected")
        remote.close("user disconnected")
        ble.disconnect()
        cloud.stop()
        _ui.update { it.cleared() }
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
            if (!sendCommand(RemoteCamProtocol.Ble.cameraReset())) {
                _ui.update { it.copy(notice = "Couldn't reach the camera.") }
            }
        }
    }

    fun rebootCamera() {
        stream.close("camera rebooting")
        remote.close("camera rebooting")
        viewModelScope.launch { sendCommand(RemoteCamProtocol.Ble.reboot()) }
    }

    fun forgetWifi() {
        stream.close()
        viewModelScope.launch { ble.send(RemoteCamProtocol.Ble.forget()) }
    }

    fun setUseMobileData(enabled: Boolean) = _ui.update { it.copy(useMobileData = enabled) }

    fun connectRemote() {
        _ui.update { it.copy(videoNote = null) }
        openRemoteLink(null)
    }

    fun disconnectRemote() {
        _ui.update { it.copy(videoNote = "You closed the direct link.") }
        remote.close("user closed remote link")
        if (_ui.value.canSendCommands) viewModelScope.launch { sendCommand(RemoteCamProtocol.Ble.p2pStop()) }
    }

    fun startStream() {
        if (_ui.value.cameraInUse) return
        _ui.update { it.copy(videoNote = null) }
        val remoteMode = remote.isActive || _ui.value.remoteOnly
        if (remote.isActive && _ui.value.stream is StreamStatus.Error) remote.close("retrying")
        abr.useRemoteProfile(remoteMode)
        abr.onStreamStarted()
        if (remote.isActive) {
            remote.start(abr.settings)
            return
        }
        if (_ui.value.remoteOnly) {
            openRemoteLink(abr.settings)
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
        _ui.update { it.copy(videoNote = "You stopped the video.") }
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

    // Reads the camera profile over Bluetooth and saves it, so this phone can reach the camera from anywhere.
    private fun pairWithCamera() {
        val device = _ui.value.selected ?: return
        if (_ui.value.bleLink != BleLink.Ready) return
        _ui.update { it.copy(pairing = PairingStatus.Reading) }
        viewModelScope.launch {
            val profile = CameraProfile.parse(ble.readProfile(), device.address)
            val saved = _ui.value.activeCamera
            when (profile) {
                is CameraProfile.Ready -> {
                    val camera = if (saved != null && saved.sameLogin(profile.camera)) saved else profile.camera
                    val cameras = cameraStore.save(camera)
                    _ui.update { it.copy(cameras = cameras, activeCamera = camera, pairing = PairingStatus.Saved) }
                    cloud.watch(camera)
                }
                CameraProfile.WindowClosed ->
                    _ui.update { it.copy(pairing = if (saved != null) PairingStatus.Saved else PairingStatus.WindowClosed) }
                CameraProfile.NoCloud -> _ui.update { it.copy(pairing = PairingStatus.NoCloud) }
                CameraProfile.Invalid ->
                    _ui.update { it.copy(pairing = if (saved != null) PairingStatus.Saved else PairingStatus.Failed) }
            }
        }
    }

    private fun openRemoteLink(startWith: StreamSettings?) {
        if (_ui.value.cameraInUse) return
        val device = _ui.value.device ?: return
        viewModelScope.launch {
            stream.disconnect("switching to remote link")
            val route = _ui.value.signalRoute
            val local = remote.prepare(_ui.value.useMobileData) ?: return@launch
            if (route == null) {
                remote.fail(_ui.value.signalProblem)
                return@launch
            }
            val camera = _ui.value.cameraP2p
            if (camera == null || !camera.isKnown) {
                remote.fail("The camera hasn't found its public address yet. Wait a few seconds and try again.")
                return@launch
            }
            val command = RemoteCamProtocol.Ble.p2p(local.host, local.port, replaces = _ui.value.ownSessionId)
            val token = when (route) {
                SignalVia.Bluetooth -> device.token.takeIf { ble.send(command) }
                else -> cloud.send(command)?.let(cloud::linkToken)
            }
            if (token == null) {
                remote.fail("Couldn't send this phone's address to the camera over ${route.label.lowercase()}.")
                return@launch
            }
            remote.connect(camera.host, camera.port, token, startWith)
        }
    }

    private suspend fun sendCommand(json: String): Boolean =
        if (_ui.value.bleLink == BleLink.Ready) ble.send(json) else cloud.send(json) != null

    private fun savedFor(device: ScannedDevice): SavedCamera? =
        _ui.value.cameras.firstOrNull { it.bleAddress == device.address || it.id == device.name }

    private fun SavedCamera.sameLogin(other: SavedCamera) =
        id == other.id && host == other.host && port == other.port && user == other.user && pass == other.pass && key == other.key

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
        val restarted = previous != null &&
            ((previous.token.isNotBlank() && next.token.isNotBlank() && previous.token != next.token) ||
                (previous.nonce.isNotBlank() && next.nonce.isNotBlank() && previous.nonce != next.nonce))
        if (restarted) {
            stream.close("camera rebooted")
            remote.close("camera rebooted")
        } else if (next.wifi != WifiStatus.Connected) {
            stream.close("camera left WiFi")
        }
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
        cloud.release()
    }

    private companion object {
        const val SCAN_DURATION_MS = 15_000L
        const val BLE_RESUME_DELAY_MS = 2_000L
        const val UNPAIR_SETTLE_MS = 600L
    }
}
