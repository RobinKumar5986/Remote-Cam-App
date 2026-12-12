package com.kgjr.remotecam.ui

import com.kgjr.remotecam.core.model.DeviceState
import com.kgjr.remotecam.core.model.PicturePreset
import com.kgjr.remotecam.core.model.PictureSettings
import com.kgjr.remotecam.core.model.ScannedDevice
import com.kgjr.remotecam.core.model.StreamProfile
import com.kgjr.remotecam.core.model.WifiStatus
import com.kgjr.remotecam.data.ble.BleLink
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
    val phoneWifi: PhoneWifi? = null,
    val notice: String? = null,
    val stream: StreamStatus = StreamStatus.Idle,
    val fps: Int = 0,
    val profile: StreamProfile = StreamProfile.Balanced,
    val picturePreset: PicturePreset = PicturePreset.Default,
    val picture: PictureSettings = PicturePreset.Default.settings ?: PictureSettings(),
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
