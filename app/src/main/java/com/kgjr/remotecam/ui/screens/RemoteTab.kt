package com.kgjr.remotecam.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.kgjr.remotecam.data.ble.BleLink
import com.kgjr.remotecam.data.stream.StreamStatus
import com.kgjr.remotecam.ui.RemoteCamUiState
import com.kgjr.remotecam.ui.components.Hint
import com.kgjr.remotecam.ui.components.InfoRow
import com.kgjr.remotecam.ui.components.Notice
import com.kgjr.remotecam.ui.components.PrimaryButton
import com.kgjr.remotecam.ui.components.RcCard
import com.kgjr.remotecam.ui.components.SecondaryButton
import com.kgjr.remotecam.ui.components.StatusChip
import com.kgjr.remotecam.ui.components.Tone
import com.kgjr.remotecam.ui.theme.RcColors
import com.kgjr.remotecam.ui.theme.Space

@Composable
fun RemoteTab(state: RemoteCamUiState, actions: CameraActions) {
    val camera = state.cameraP2p
    val phone = state.phoneEndpoint
    val failed = state.remoteActive && state.stream is StreamStatus.Error
    val chip = when {
        failed -> "Failed" to Tone.Danger
        state.remoteActive && state.stream is StreamStatus.Streaming -> "Live" to Tone.Live
        state.remoteActive && state.stream is StreamStatus.Ready -> "Connected" to Tone.Success
        state.remoteActive -> "Connecting" to Tone.Warning
        else -> "Off" to Tone.Neutral
    }

    Column(verticalArrangement = Arrangement.spacedBy(Space.lg)) {
        RcCard("Remote link", trailing = { StatusChip(chip.first, chip.second) }) {
            Hint("Watch from anywhere. Addresses are swapped over Bluetooth for now; MQTT replaces that later.")

            InfoRow(
                "Camera",
                camera?.takeIf { it.isKnown }?.let { "${it.publicEndpoint} · ${it.nat}" } ?: "Finding address…",
                natTone(camera?.nat),
            )
            InfoRow("This phone", phone?.let { "$it · ${it.nat}" } ?: "Not checked yet", natTone(phone?.nat))

            if (camera?.nat == "symmetric" || phone?.nat == "symmetric") {
                Notice("A strict (symmetric) NAT was detected. A direct link will probably fail; a relay would be needed.")
            }
            if (state.remotePhase.isNotBlank()) {
                Hint(state.remotePhase, if (failed) RcColors.Danger else RcColors.AccentText)
            }

            if (state.remoteActive) {
                SecondaryButton("Close remote link", actions.onDisconnectRemote, Modifier.fillMaxWidth())
            } else {
                PrimaryButton(
                    text = "Connect remotely",
                    onClick = actions.onConnectRemote,
                    enabled = state.bleLink == BleLink.Ready && camera?.isKnown == true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        RcCard("Network") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Use mobile data", style = MaterialTheme.typography.bodyMedium, color = RcColors.TextPrimary)
                    Hint("Tests the link exactly as if you were away from home.", RcColors.TextMuted)
                }
                Switch(
                    checked = state.useMobileData,
                    onCheckedChange = actions.onUseMobileDataChange,
                    enabled = !state.remoteActive,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = RcColors.OnAccent,
                        checkedTrackColor = RcColors.Accent,
                        uncheckedThumbColor = RcColors.TextSecondary,
                        uncheckedTrackColor = RcColors.SurfaceHigh,
                        uncheckedBorderColor = RcColors.OutlineStrong,
                    ),
                )
            }
        }
    }
}

private fun natTone(nat: String?) = when (nat) {
    "cone" -> Tone.Success
    "symmetric" -> Tone.Danger
    null -> Tone.Neutral
    else -> Tone.Warning
}
