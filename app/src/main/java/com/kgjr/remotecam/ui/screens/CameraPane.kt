package com.kgjr.remotecam.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.kgjr.remotecam.core.model.DeviceState
import com.kgjr.remotecam.core.model.LatencyMode
import com.kgjr.remotecam.core.model.PicturePreset
import com.kgjr.remotecam.core.model.PictureSettings
import com.kgjr.remotecam.core.model.QualityChoice
import com.kgjr.remotecam.core.model.WifiStatus
import com.kgjr.remotecam.data.ble.BleLink
import com.kgjr.remotecam.data.stream.StreamStatus
import com.kgjr.remotecam.ui.RemoteCamUiState
import com.kgjr.remotecam.ui.components.Hint
import com.kgjr.remotecam.ui.components.InlineProgress
import com.kgjr.remotecam.ui.components.Notice
import com.kgjr.remotecam.ui.components.PrimaryButton
import com.kgjr.remotecam.ui.components.QuietButton
import com.kgjr.remotecam.ui.components.RcCard
import com.kgjr.remotecam.ui.components.SecondaryButton
import com.kgjr.remotecam.ui.components.SegmentedTabs
import com.kgjr.remotecam.ui.components.StatusChip
import com.kgjr.remotecam.ui.components.Tone
import com.kgjr.remotecam.ui.theme.RcColors
import com.kgjr.remotecam.ui.theme.Space

data class CameraActions(
    val onLeave: () -> Unit,
    val onRetry: () -> Unit,
    val onReconnectBle: () -> Unit,
    val onSsidChange: (String) -> Unit,
    val onPasswordChange: (String) -> Unit,
    val onRefreshWifi: () -> Unit,
    val onSendWifi: () -> Unit,
    val onEditWifi: () -> Unit,
    val onCancelEditWifi: () -> Unit,
    val onForgetWifi: () -> Unit,
    val onResetCamera: () -> Unit,
    val onRebootCamera: () -> Unit,
    val onStartStream: () -> Unit,
    val onStopStream: () -> Unit,
    val onQualityChange: (QualityChoice) -> Unit,
    val onLatencyChange: (LatencyMode) -> Unit,
    val onPictureChange: (PictureSettings) -> Unit,
    val onPresetSelect: (PicturePreset) -> Unit,
    val onResetAll: () -> Unit,
    val onConnectRemote: () -> Unit,
    val onDisconnectRemote: () -> Unit,
    val onUseMobileDataChange: (Boolean) -> Unit,
)

private val Tabs = listOf("Status", "Remote", "Quality", "Picture")

@Composable
fun CameraPane(state: RemoteCamUiState, actions: CameraActions) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val device = state.device
    val link = state.bleLink

    Column(verticalArrangement = Arrangement.spacedBy(Space.lg)) {
        DeviceHeader(state, actions.onLeave)

        when {
            device != null && device.isReachable && !state.showWifiForm -> {
                VideoCard(state, device, actions)
                SegmentedTabs(Tabs, tab) { tab = it }
                when (tab) {
                    0 -> StatusTab(state, device, actions)
                    1 -> RemoteTab(state, actions)
                    2 -> QualityTab(state, actions)
                    else -> PictureTab(state, actions)
                }
            }
            link is BleLink.Failed -> RcCard("Bluetooth") {
                Notice(link.reason, Tone.Danger)
                PrimaryButton("Try again", actions.onRetry, Modifier.fillMaxWidth())
            }
            link != BleLink.Ready -> RcCard("Bluetooth") {
                InlineProgress("Connecting to ${state.selected?.name ?: "camera"}…")
            }
            device == null -> RcCard("Bluetooth") { InlineProgress("Reading camera status…") }
            state.showWifiForm -> WifiSetupCard(state, device, actions)
            device.wifi == WifiStatus.Connecting -> RcCard("WiFi") { InlineProgress("Joining ${device.ssid}…") }
            else -> RcCard("WiFi") { InlineProgress("Waiting for the camera to come online…") }
        }
    }
}

@Composable
private fun DeviceHeader(state: RemoteCamUiState, onLeave: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            Text(
                state.selected?.name ?: "Camera",
                style = MaterialTheme.typography.titleLarge,
                color = RcColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val (label, tone) = when (state.bleLink) {
                BleLink.Ready -> "Bluetooth connected" to Tone.Success
                BleLink.Connecting -> "Connecting…" to Tone.Warning
                is BleLink.Failed -> "Bluetooth lost" to Tone.Danger
                BleLink.Disconnected -> (if (state.wantsVideo) "Bluetooth paused for video" else "Bluetooth off") to Tone.Neutral
            }
            StatusChip(label, tone)
        }
        QuietButton("Disconnect", onLeave, Tone.Neutral)
    }
}

@Composable
private fun VideoCard(state: RemoteCamUiState, device: DeviceState, actions: CameraActions) {
    val (label, tone) = streamStatus(state.stream)
    RcCard("Live video", trailing = { StatusChip(label, tone) }) {
        Hint(
            if (state.remoteActive) "Direct over the internet. No server in between."
            else "Over ${device.ssid}. Keep this phone on the same WiFi."
        )
        (state.stream as? StreamStatus.Error)?.let { Notice(it.message, Tone.Danger) }
        (state.stream as? StreamStatus.Reconnecting)?.let { Notice("Connection dropped. Reconnecting (attempt ${it.attempt})…") }
        if (!device.hasCamera) {
            Notice("The camera module isn't responding. The board retries on its own every few seconds; you can also force it.", Tone.Danger)
            if (state.bleLink == BleLink.Ready) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                    SecondaryButton("Retry camera", actions.onResetCamera, Modifier.weight(1f))
                    SecondaryButton("Restart board", actions.onRebootCamera, Modifier.weight(1f))
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(Space.md)) {
            PrimaryButton(
                text = "Start video",
                onClick = actions.onStartStream,
                enabled = !state.wantsVideo && device.hasCamera,
                loading = state.isStreamBusy,
                modifier = Modifier.weight(1f),
            )
            PrimaryButton(
                text = "Stop",
                onClick = actions.onStopStream,
                enabled = state.wantsVideo,
                danger = true,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

internal fun streamStatus(stream: StreamStatus): Pair<String, Tone> = when (stream) {
    is StreamStatus.Streaming -> "Live" to Tone.Live
    is StreamStatus.Reconnecting -> "Reconnecting" to Tone.Warning
    is StreamStatus.Ready -> "Ready" to Tone.Success
    StreamStatus.Connecting -> "Connecting" to Tone.Warning
    is StreamStatus.Error -> "Error" to Tone.Danger
    StreamStatus.Idle -> "Off" to Tone.Neutral
}
