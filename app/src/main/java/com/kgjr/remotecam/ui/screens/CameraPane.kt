package com.kgjr.remotecam.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kgjr.remotecam.core.model.DeviceState
import com.kgjr.remotecam.core.model.PicturePreset
import com.kgjr.remotecam.core.model.PictureSettings
import com.kgjr.remotecam.core.model.StreamProfile
import com.kgjr.remotecam.core.model.WifiStatus
import com.kgjr.remotecam.data.ble.BleLink
import com.kgjr.remotecam.data.stream.StreamStatus
import com.kgjr.remotecam.ui.RemoteCamUiState
import com.kgjr.remotecam.ui.components.InfoRow
import com.kgjr.remotecam.ui.components.InlineProgress
import com.kgjr.remotecam.ui.components.Notice
import com.kgjr.remotecam.ui.components.PanelSection
import com.kgjr.remotecam.ui.components.PrimaryButton
import com.kgjr.remotecam.ui.components.QuietButton
import com.kgjr.remotecam.ui.components.RcTextField
import com.kgjr.remotecam.ui.components.SecondaryButton
import com.kgjr.remotecam.ui.theme.RcColors

data class CameraActions(
    val onLeave: () -> Unit,
    val onRetry: () -> Unit,
    val onReconnectBle: () -> Unit,
    val onSsidChange: (String) -> Unit,
    val onPasswordChange: (String) -> Unit,
    val onUsePhoneWifi: () -> Unit,
    val onSendWifi: () -> Unit,
    val onEditWifi: () -> Unit,
    val onCancelEditWifi: () -> Unit,
    val onForgetWifi: () -> Unit,
    val onStartStream: () -> Unit,
    val onStopStream: () -> Unit,
    val onProfileChange: (StreamProfile) -> Unit,
    val onPictureChange: (PictureSettings) -> Unit,
    val onPresetSelect: (PicturePreset) -> Unit,
    val onResetAll: () -> Unit,
)

@Composable
fun CameraPane(state: RemoteCamUiState, actions: CameraActions) {
    val name = state.selected?.name ?: "Camera"

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                name,
                style = MaterialTheme.typography.titleMedium,
                color = RcColors.TextPrimary,
                modifier = Modifier.weight(1f),
            )
            QuietButton("Disconnect", actions.onLeave, color = RcColors.TextSecondary)
        }

        val known = state.device
        if (known != null && known.isReachable && state.bleLink != BleLink.Ready && !state.showWifiForm) {
            StatusSection(known, state.bleLink, state.stream)
            Notice(
                if (state.wantsVideo) "Bluetooth is paused while video is live so WiFi runs at full speed."
                else "Bluetooth is off. Reconnect to change WiFi settings."
            )
            StreamSection(state, known, actions)
            VideoSettings(state, actions)
            if (!state.wantsVideo) SecondaryButton("Reconnect Bluetooth", actions.onReconnectBle, Modifier.fillMaxWidth())
            return@Column
        }

        when (val link = state.bleLink) {
            BleLink.Disconnected, BleLink.Connecting -> PanelSection("Bluetooth") {
                InlineProgress("Connecting to $name…")
            }
            is BleLink.Failed -> PanelSection("Bluetooth") {
                Notice(link.reason, RcColors.Danger)
                PrimaryButton("Try again", actions.onRetry, Modifier.fillMaxWidth())
            }
            BleLink.Ready -> {
                val device = state.device
                if (device == null) {
                    PanelSection("Bluetooth") { InlineProgress("Reading camera status…") }
                } else {
                    StatusSection(device, state.bleLink, state.stream)
                    when {
                        state.showWifiForm -> WifiForm(state, device, actions)
                        device.wifi == WifiStatus.Connecting -> PanelSection("WiFi") {
                            InlineProgress("Joining ${device.ssid}…")
                        }
                        device.isReachable -> {
                            StreamSection(state, device, actions)
                            VideoSettings(state, actions)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VideoSettings(state: RemoteCamUiState, actions: CameraActions) {
    VideoSettingsSection(
        profile = state.profile,
        preset = state.picturePreset,
        picture = state.picture,
        onProfileChange = actions.onProfileChange,
        onPresetSelect = actions.onPresetSelect,
        onPictureChange = actions.onPictureChange,
        onResetAll = actions.onResetAll,
    )
}

@Composable
private fun StatusSection(device: DeviceState, link: BleLink, stream: StreamStatus) {
    val bleReady = link == BleLink.Ready
    PanelSection("Status") {
        InfoRow("Bluetooth", if (bleReady) "Connected" else "Disconnected", if (bleReady) RcColors.Success else RcColors.Warning)
        InfoRow("WiFi", wifiLabel(device), wifiColor(device.wifi))
        InfoRow("Camera", if (device.hasCamera) device.camera else "Not detected", if (device.hasCamera) RcColors.Success else RcColors.Danger)
        InfoRow("Video", streamLabel(stream), streamColor(stream))
    }
}

@Composable
private fun WifiForm(state: RemoteCamUiState, device: DeviceState, actions: CameraActions) {
    PanelSection("Connect camera to WiFi") {
        if (device.wifi == WifiStatus.Failed) {
            Notice("Couldn't join ${device.ssid}. Check the password and that it is a 2.4 GHz network.", RcColors.Danger)
        }

        val phone = state.phoneWifi
        if (phone != null && phone.ssid != state.ssid) {
            QuietButton("Use ${phone.ssid}", actions.onUsePhoneWifi)
        }
        if (phone != null && phone.ssid == state.ssid && phone.is5Ghz) {
            Notice("Your phone is on 5 GHz. The ESP32 only supports 2.4 GHz networks.")
        }

        RcTextField(state.ssid, actions.onSsidChange, "WiFi name (SSID)", enabled = !state.sendingWifi)
        RcTextField(state.password, actions.onPasswordChange, "Password", isPassword = true, enabled = !state.sendingWifi)

        Text(
            "Android doesn't let apps read saved WiFi passwords, so type it once. The camera saves it for future power cuts.",
            style = MaterialTheme.typography.bodySmall,
            color = RcColors.TextMuted,
        )

        state.notice?.let { Notice(it, RcColors.Danger) }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (state.editingWifi && device.isReachable) {
                SecondaryButton("Cancel", actions.onCancelEditWifi, Modifier.weight(1f))
            }
            PrimaryButton(
                text = "Send to camera",
                onClick = actions.onSendWifi,
                enabled = state.canSendWifi,
                loading = state.sendingWifi,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun StreamSection(state: RemoteCamUiState, device: DeviceState, actions: CameraActions) {
    PanelSection("Live video") {
        Text(
            "Keep this phone on ${device.ssid} to watch. Video goes straight from the camera to this phone.",
            style = MaterialTheme.typography.bodySmall,
            color = RcColors.TextSecondary,
        )

        (state.stream as? StreamStatus.Error)?.let { Notice(it.message, RcColors.Danger) }
        (state.stream as? StreamStatus.Reconnecting)?.let { Notice("Connection dropped (${it.reason}). Reconnecting…") }
        if (!device.hasCamera) Notice("The camera module wasn't detected. See the firmware README.", RcColors.Danger)

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PrimaryButton(
                text = "Start video",
                onClick = actions.onStartStream,
                enabled = !state.wantsVideo && device.hasCamera,
                loading = state.isStreamBusy,
                modifier = Modifier.weight(1f),
            )
            PrimaryButton(
                text = "Stop video",
                onClick = actions.onStopStream,
                enabled = state.wantsVideo,
                danger = true,
                modifier = Modifier.weight(1f),
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            QuietButton("Change WiFi", actions.onEditWifi)
            QuietButton("Forget WiFi", actions.onForgetWifi, color = RcColors.Danger)
        }
    }
}

private fun wifiLabel(device: DeviceState) = when (device.wifi) {
    WifiStatus.Connected -> "${device.ssid} · ${device.ip}"
    WifiStatus.Connecting -> "Joining…"
    WifiStatus.Failed -> "Failed"
    WifiStatus.Idle -> "Not set up"
}

private fun wifiColor(status: WifiStatus) = when (status) {
    WifiStatus.Connected -> RcColors.Success
    WifiStatus.Connecting -> RcColors.Warning
    WifiStatus.Failed -> RcColors.Danger
    WifiStatus.Idle -> RcColors.TextMuted
}

private fun streamLabel(stream: StreamStatus) = when (stream) {
    is StreamStatus.Streaming -> "Live"
    is StreamStatus.Reconnecting -> "Reconnecting (${stream.attempt})…"
    is StreamStatus.Ready -> "Connected"
    StreamStatus.Connecting -> "Connecting…"
    is StreamStatus.Error -> "Error"
    StreamStatus.Idle -> "Off"
}

private fun streamColor(stream: StreamStatus) = when (stream) {
    is StreamStatus.Streaming -> RcColors.Live
    is StreamStatus.Reconnecting -> RcColors.Warning
    is StreamStatus.Ready -> RcColors.Success
    StreamStatus.Connecting -> RcColors.Warning
    is StreamStatus.Error -> RcColors.Danger
    StreamStatus.Idle -> RcColors.TextMuted
}
