package com.kgjr.remotecam.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.kgjr.remotecam.core.model.DeviceState
import com.kgjr.remotecam.core.model.WifiStatus
import com.kgjr.remotecam.data.ble.BleLink
import com.kgjr.remotecam.ui.RemoteCamUiState
import com.kgjr.remotecam.ui.components.InfoRow
import com.kgjr.remotecam.ui.components.Notice
import com.kgjr.remotecam.ui.components.RcCard
import com.kgjr.remotecam.ui.components.SecondaryButton
import com.kgjr.remotecam.ui.components.Tone
import com.kgjr.remotecam.ui.theme.Space

@Composable
fun StatusTab(state: RemoteCamUiState, device: DeviceState, actions: CameraActions) {
    val bleReady = state.bleLink == BleLink.Ready

    Column(verticalArrangement = Arrangement.spacedBy(Space.lg)) {
        RcCard("Camera") {
            InfoRow("Sensor", if (device.hasCamera) device.camera else "Not detected", if (device.hasCamera) Tone.Success else Tone.Danger)
            InfoRow("Firmware", device.firmware.ifBlank { "—" }, Tone.Neutral)
            InfoRow("Bluetooth", if (bleReady) "Connected" else "Off", if (bleReady) Tone.Success else Tone.Neutral)
            InfoRow("Internet signaling", cloudLabel(device.cloud), cloudTone(device.cloud))
            val (videoLabel, videoTone) = streamStatus(state.stream)
            InfoRow("Video", videoLabel, videoTone)
            if (state.canSendCommands && !state.wantsVideo) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                    SecondaryButton("Retry camera", actions.onResetCamera, Modifier.weight(1f))
                    SecondaryButton("Restart board", actions.onRebootCamera, Modifier.weight(1f))
                }
            }
        }

        RcCard("WiFi") {
            InfoRow("Network", device.ssid.ifBlank { "—" }, wifiTone(device.wifi))
            InfoRow("Address", device.ip.ifBlank { "—" }, Tone.Neutral)
            InfoRow("Signal", if (device.rssi != 0) "${device.rssi} dBm · ${signalWord(device.rssi)}" else "—", signalTone(device.rssi))

            if (state.remoteOnly) {
                Notice("WiFi settings can only be changed nearby, over Bluetooth.", Tone.Info)
            } else if (!bleReady) {
                Notice(
                    if (state.wantsVideo) "Bluetooth pauses while video is live so WiFi gets full speed. Stop the video to change WiFi."
                    else "Reconnect Bluetooth to change WiFi settings.",
                    Tone.Info,
                )
                if (!state.wantsVideo) SecondaryButton("Reconnect Bluetooth", actions.onReconnectBle, Modifier.fillMaxWidth())
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                    SecondaryButton("Change WiFi", actions.onEditWifi, Modifier.weight(1f))
                    SecondaryButton("Forget", actions.onForgetWifi, Modifier.weight(1f))
                }
            }
        }
    }
}

private fun wifiTone(status: WifiStatus) = when (status) {
    WifiStatus.Connected -> Tone.Success
    WifiStatus.Connecting -> Tone.Warning
    WifiStatus.Failed -> Tone.Danger
    WifiStatus.Idle -> Tone.Neutral
}

private fun signalWord(rssi: Int) = when {
    rssi >= -60 -> "strong"
    rssi >= -72 -> "good"
    else -> "weak"
}

private fun signalTone(rssi: Int) = when {
    rssi == 0 -> Tone.Neutral
    rssi >= -60 -> Tone.Success
    rssi >= -72 -> Tone.Warning
    else -> Tone.Danger
}

private fun cloudLabel(state: String) = when (state) {
    "online" -> "Connected"
    "connecting" -> "Connecting…"
    else -> "Not set up"
}

private fun cloudTone(state: String) = when (state) {
    "online" -> Tone.Success
    "connecting" -> Tone.Warning
    else -> Tone.Neutral
}
