package com.kgjr.remotecam.ui

import com.kgjr.remotecam.core.model.DeviceState
import com.kgjr.remotecam.core.model.P2pInfo
import com.kgjr.remotecam.core.model.PicturePreset
import com.kgjr.remotecam.core.model.PictureSettings
import com.kgjr.remotecam.core.model.ScannedDevice
import com.kgjr.remotecam.core.model.LatencyMode
import com.kgjr.remotecam.core.model.QualityChoice
import com.kgjr.remotecam.core.model.WifiStatus
import com.kgjr.remotecam.data.ble.BleLink
import com.kgjr.remotecam.data.p2p.PublicEndpoint
import com.kgjr.remotecam.data.stream.LinkStats
import com.kgjr.remotecam.data.stream.StreamStatus
import com.kgjr.remotecam.data.wifi.PhoneWifi

data class RemoteCamUiState(
    val bluetoothOn: Boolean = true,
    val scanning: Boolean = false,
    val scanError: String? = null,
    val devices: List<ScannedDevice> = emptyList(),
    val selected: ScannedDevice? = null,
    val lastDeviceAddress: String? = null,
    val bleLink: BleLink = BleLink.Disconnected,
    val device: DeviceState? = null,
    val ssid: String = "",
    val password: String = "",
    val editingWifi: Boolean = false,
    val sendingWifi: Boolean = false,
    val refreshingWifi: Boolean = false,
    val phoneWifi: PhoneWifi? = null,
    val notice: String? = null,
    val stream: StreamStatus = StreamStatus.Idle,
    val fps: Int = 0,
    val quality: QualityChoice = QualityChoice.Auto,
    val activeLevel: String = "",
    val latency: LatencyMode = LatencyMode.Balanced,
    val link: LinkStats = LinkStats(),
    val picturePreset: PicturePreset = PicturePreset.Default,
    val picture: PictureSettings = PicturePreset.Default.settings ?: PictureSettings(),
    val cameraP2p: P2pInfo? = null,
    val phoneEndpoint: PublicEndpoint? = null,
    val remotePhase: String = "",
    val remoteActive: Boolean = false,
    val useMobileData: Boolean = true,
) {
    val showWifiForm: Boolean
        get() = editingWifi || device?.wifi == WifiStatus.Idle || device?.wifi == WifiStatus.Failed

    val canSendWifi: Boolean
        get() = ssid.isNotBlank() && ssid.length <= 32 && password.length <= 64 && !sendingWifi

    val isStreaming: Boolean
        get() = stream is StreamStatus.Streaming

    val isStreamBusy: Boolean
        get() = stream is StreamStatus.Connecting || stream is StreamStatus.Reconnecting

    val wantsVideo: Boolean
        get() = isStreaming || isStreamBusy
}
