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
import com.kgjr.remotecam.data.cloud.CloudLink
import com.kgjr.remotecam.data.stream.StreamStatus
import com.kgjr.remotecam.ui.PairingStatus
import com.kgjr.remotecam.ui.RemoteCamUiState
import com.kgjr.remotecam.ui.SignalVia
import com.kgjr.remotecam.ui.components.Hint
import com.kgjr.remotecam.ui.components.InfoRow
import com.kgjr.remotecam.ui.components.Notice
import com.kgjr.remotecam.ui.components.PrimaryButton
import com.kgjr.remotecam.ui.components.RcCard
import com.kgjr.remotecam.ui.components.SecondaryButton
import com.kgjr.remotecam.ui.components.SegmentedTabs
import com.kgjr.remotecam.ui.components.StatusChip
import com.kgjr.remotecam.ui.components.Tone
import com.kgjr.remotecam.ui.theme.RcColors
import com.kgjr.remotecam.ui.theme.Space

@Composable
fun RemoteTab(state: RemoteCamUiState, actions: CameraActions) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.lg)) {
        AccessCard(state, actions)
        AddressExchangeCard(state, actions)
        LinkCard(state, actions)
        NetworkCard(state, actions)
    }
}

@Composable
private fun AccessCard(state: RemoteCamUiState, actions: CameraActions) {
    val name = state.selected?.name ?: "this camera"
    val (chip, tone) = when (state.pairing) {
        PairingStatus.Saved -> "Saved" to Tone.Success
        PairingStatus.Reading -> "Pairing…" to Tone.Warning
        PairingStatus.WindowClosed -> "Pairing closed" to Tone.Warning
        PairingStatus.NoCloud -> "Not set up" to Tone.Neutral
        PairingStatus.Failed -> "Failed" to Tone.Danger
        PairingStatus.Idle -> "Not saved" to Tone.Neutral
    }
    RcCard("Remote access", trailing = { StatusChip(chip, tone) }) {
        Hint(
            when (state.pairing) {
                PairingStatus.Saved -> "This phone can open $name from anywhere. Over Bluetooth the camera handed it a broker login and a private pairing key."
                PairingStatus.Reading -> "Reading the camera's remote profile over Bluetooth…"
                PairingStatus.WindowClosed -> "The camera only shares its profile for 10 minutes after power-on. Unplug it, plug it back in, then connect again."
                PairingStatus.NoCloud -> "This camera's firmware has no broker login, so it only works nearby."
                PairingStatus.Failed -> "The camera's reply couldn't be read. Try again."
                PairingStatus.Idle -> "Connect over Bluetooth to save this camera for remote viewing."
            }
        )
        state.activeCamera?.let { camera ->
            InfoRow("Camera ID", camera.id, Tone.Neutral)
            InfoRow("Broker", camera.host.substringBefore('.'), Tone.Neutral)
            InfoRow("Pairing key", "Stored on this phone", Tone.Success)
        }
        if (state.bleReady) {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                if (state.pairing != PairingStatus.Saved) {
                    SecondaryButton(
                        "Save for remote",
                        actions.onSaveForRemote,
                        Modifier.weight(1f),
                        enabled = state.pairing != PairingStatus.Reading,
                    )
                }
                SecondaryButton("Reset access", actions.onResetRemoteAccess, Modifier.weight(1f))
            }
            Hint("Reset gives the camera a new key. Every saved phone, this one included, has to pair again.", RcColors.TextMuted)
        }
    }
}

@Composable
private fun AddressExchangeCard(state: RemoteCamUiState, actions: CameraActions) {
    val route = state.signalRoute
    RcCard(
        "Address exchange",
        trailing = { StatusChip(route?.label ?: "Unavailable", if (route != null) Tone.Success else Tone.Warning) },
    ) {
        Hint("Before video starts, the phone and camera swap public addresses. Pick how that happens.")
        SegmentedTabs(SignalVia.entries.map { it.label }, state.signalVia.ordinal) {
            actions.onSignalViaChange(SignalVia.entries[it])
        }
        Hint(
            when (state.signalVia) {
                SignalVia.Auto -> "Bluetooth while the camera is nearby, otherwise the internet broker."
                SignalVia.Bluetooth -> "Only within Bluetooth range. Nothing goes through the internet."
                SignalVia.Internet -> "Through the MQTT broker, signed with the pairing key. Works from anywhere."
            },
            RcColors.TextMuted,
        )
        InfoRow("Bluetooth", if (state.bleReady) "Connected" else "Not connected", if (state.bleReady) Tone.Success else Tone.Neutral)
        InfoRow("Internet broker", brokerLabel(state), if (state.internetReady) Tone.Success else brokerTone(state))
        if (route == null) Notice(state.signalProblem)
    }
}

@Composable
private fun LinkCard(state: RemoteCamUiState, actions: CameraActions) {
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

    RcCard("Direct link", trailing = { StatusChip(chip.first, chip.second) }) {
        Hint("Video always flows straight from camera to phone. No server sees it.")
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
            SecondaryButton("Close direct link", actions.onDisconnectRemote, Modifier.fillMaxWidth())
        } else {
            PrimaryButton(
                text = "Connect directly",
                onClick = actions.onConnectRemote,
                enabled = state.signalRoute != null && camera?.isKnown == true && !state.cameraInUse,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun NetworkCard(state: RemoteCamUiState, actions: CameraActions) {
    RcCard("Network") {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Prefer mobile data", style = MaterialTheme.typography.bodyMedium, color = RcColors.TextPrimary)
                Hint(
                    if (state.useMobileData) "Uses mobile data to test as if you were away from home. Falls back to WiFi if there's none."
                    else "Uses whatever internet this phone has right now, WiFi or mobile data.",
                    RcColors.TextMuted,
                )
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

private fun brokerLabel(state: RemoteCamUiState): String = when {
    state.activeCamera == null -> "Camera not saved"
    state.cloudLink is CloudLink.Failed -> "Failed"
    state.cloudLink != CloudLink.Online -> "Connecting…"
    state.cameraReachable == true -> "Camera online"
    state.cameraReachable == false -> "Camera offline"
    else -> "Waiting for camera"
}

private fun brokerTone(state: RemoteCamUiState): Tone = when {
    state.activeCamera == null -> Tone.Neutral
    state.cloudLink is CloudLink.Failed || state.cameraReachable == false -> Tone.Danger
    else -> Tone.Warning
}

private fun natTone(nat: String?) = when (nat) {
    "cone" -> Tone.Success
    "symmetric" -> Tone.Danger
    null -> Tone.Neutral
    else -> Tone.Warning
}
