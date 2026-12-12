package com.kgjr.remotecam.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kgjr.remotecam.core.model.ScannedDevice
import com.kgjr.remotecam.ui.RemoteCamUiState
import com.kgjr.remotecam.ui.components.Hint
import com.kgjr.remotecam.ui.components.InlineProgress
import com.kgjr.remotecam.ui.components.Notice
import com.kgjr.remotecam.ui.components.PrimaryButton
import com.kgjr.remotecam.ui.components.RcCard
import com.kgjr.remotecam.ui.components.SecondaryButton
import com.kgjr.remotecam.ui.components.StatusChip
import com.kgjr.remotecam.ui.components.Tone
import com.kgjr.remotecam.ui.theme.Radius
import com.kgjr.remotecam.ui.theme.RcColors
import com.kgjr.remotecam.ui.theme.Space

@Composable
fun FindCameraPane(
    state: RemoteCamUiState,
    onScan: () -> Unit,
    onEnableBluetooth: () -> Unit,
    onSelect: (ScannedDevice) -> Unit,
) {
    RcCard(
        "Find your camera",
        trailing = { if (state.scanning) StatusChip("Scanning", Tone.Info) },
    ) {
        Hint("Power the ESP32 and keep it within a few metres. It shows up here over Bluetooth.")

        when {
            !state.bluetoothOn -> {
                Notice("Bluetooth is off.")
                PrimaryButton("Turn on Bluetooth", onEnableBluetooth, Modifier.fillMaxWidth())
            }
            state.scanning && state.devices.isEmpty() -> InlineProgress("Searching…")
            !state.scanning -> SecondaryButton("Search again", onScan, Modifier.fillMaxWidth())
        }

        state.scanError?.let { Notice(it, Tone.Danger) }

        if (state.devices.isEmpty() && !state.scanning && state.bluetoothOn) {
            Hint("No cameras found yet.", RcColors.TextMuted)
        }

        Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            state.devices.forEach { device ->
                DeviceRow(device, isLastUsed = device.address == state.lastDeviceAddress) { onSelect(device) }
            }
        }
    }
}

@Composable
private fun DeviceRow(device: ScannedDevice, isLastUsed: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(Radius.md)
            .background(RcColors.SurfaceHigh)
            .border(1.dp, if (isLastUsed) RcColors.Accent else RcColors.Outline, Radius.md)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = Space.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                device.name,
                style = MaterialTheme.typography.titleSmall,
                color = RcColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                if (isLastUsed) "Last used · ${device.address}" else device.address,
                style = MaterialTheme.typography.bodySmall,
                color = if (isLastUsed) RcColors.AccentText else RcColors.TextMuted,
            )
        }
        Spacer(Modifier.width(Space.sm))
        StatusChip(signalLabel(device.rssi), signalTone(device.rssi))
    }
}

private fun signalLabel(rssi: Int) = when {
    rssi >= -60 -> "Strong"
    rssi >= -75 -> "Good"
    else -> "Weak"
}

private fun signalTone(rssi: Int) = when {
    rssi >= -60 -> Tone.Success
    rssi >= -75 -> Tone.Warning
    else -> Tone.Danger
}
