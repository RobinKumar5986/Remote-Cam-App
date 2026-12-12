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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.kgjr.remotecam.core.model.ScannedDevice
import com.kgjr.remotecam.ui.RemoteCamUiState
import com.kgjr.remotecam.ui.components.InlineProgress
import com.kgjr.remotecam.ui.components.Notice
import com.kgjr.remotecam.ui.components.PanelSection
import com.kgjr.remotecam.ui.components.PrimaryButton
import com.kgjr.remotecam.ui.theme.RcColors

@Composable
fun FindCameraPane(
    state: RemoteCamUiState,
    onScan: () -> Unit,
    onEnableBluetooth: () -> Unit,
    onSelect: (ScannedDevice) -> Unit,
) {
    PanelSection(title = "Find your camera") {
        Text(
            "Power the ESP32 and keep it within a few metres. It shows up here over Bluetooth.",
            style = MaterialTheme.typography.bodySmall,
            color = RcColors.TextSecondary,
        )

        when {
            !state.bluetoothOn -> {
                Notice("Bluetooth is off.")
                PrimaryButton("Turn on Bluetooth", onEnableBluetooth, Modifier.fillMaxWidth())
            }
            state.scanning -> InlineProgress("Searching…")
            else -> PrimaryButton("Search again", onScan, Modifier.fillMaxWidth())
        }

        state.scanError?.let { Notice(it, RcColors.Danger) }

        if (state.devices.isEmpty() && !state.scanning && state.bluetoothOn) {
            Text("No cameras found yet.", style = MaterialTheme.typography.bodyMedium, color = RcColors.TextMuted)
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
            .clip(RoundedCornerShape(12.dp))
            .background(RcColors.Surface)
            .border(1.dp, RcColors.Outline, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(device.name, style = MaterialTheme.typography.titleSmall, color = RcColors.TextPrimary)
            Text(
                if (isLastUsed) "Last used · ${device.address}" else device.address,
                style = MaterialTheme.typography.bodySmall,
                color = if (isLastUsed) RcColors.Accent else RcColors.TextMuted,
            )
        }
        Spacer(Modifier.padding(4.dp))
        Text(signalLabel(device.rssi), style = MaterialTheme.typography.labelMedium, color = signalColor(device.rssi))
    }
}

private fun signalLabel(rssi: Int) = when {
    rssi >= -60 -> "Strong"
    rssi >= -75 -> "Good"
    else -> "Weak"
}

private fun signalColor(rssi: Int) = when {
    rssi >= -60 -> RcColors.Success
    rssi >= -75 -> RcColors.Warning
    else -> RcColors.Danger
}
