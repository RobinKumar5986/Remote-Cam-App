package com.kgjr.remotecam.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kgjr.remotecam.core.model.DeviceState
import com.kgjr.remotecam.core.model.WifiStatus
import com.kgjr.remotecam.ui.RemoteCamUiState
import com.kgjr.remotecam.ui.components.Hint
import com.kgjr.remotecam.ui.components.Notice
import com.kgjr.remotecam.ui.components.PrimaryButton
import com.kgjr.remotecam.ui.components.RcCard
import com.kgjr.remotecam.ui.components.RcTextField
import com.kgjr.remotecam.ui.components.SecondaryButton
import com.kgjr.remotecam.ui.components.Tone
import com.kgjr.remotecam.ui.theme.RcColors
import com.kgjr.remotecam.ui.theme.Space

@Composable
fun WifiSetupCard(state: RemoteCamUiState, device: DeviceState, actions: CameraActions) {
    RcCard("Connect camera to WiFi") {
        if (device.wifi == WifiStatus.Failed) {
            Notice("Couldn't join ${device.ssid}. Check the password and that it's a 2.4 GHz network.", Tone.Danger)
        }

        RcTextField(
            value = state.ssid,
            onValueChange = actions.onSsidChange,
            label = "WiFi name (SSID)",
            enabled = !state.sendingWifi,
            trailing = {
                IconButton(onClick = actions.onRefreshWifi, enabled = !state.refreshingWifi && !state.sendingWifi) {
                    if (state.refreshingWifi) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = RcColors.Accent)
                    } else {
                        Icon(Icons.Filled.Refresh, contentDescription = "Use this phone's current WiFi")
                    }
                }
            },
        )

        val phone = state.phoneWifi
        when {
            phone == null -> Hint("Tap ↻ to fill in the WiFi this phone is on.", RcColors.TextMuted)
            phone.is5Ghz && phone.ssid == state.ssid -> Notice("This phone is on 5 GHz. The ESP32 only supports 2.4 GHz networks.")
            else -> Hint("This phone is on ${phone.ssid}.", RcColors.TextMuted)
        }

        RcTextField(state.password, actions.onPasswordChange, "Password", isPassword = true, enabled = !state.sendingWifi)
        Hint("Android can't share saved passwords with apps, so type it once. The camera remembers it after power cuts.", RcColors.TextMuted)

        state.notice?.let { Notice(it, Tone.Danger) }

        Row(horizontalArrangement = Arrangement.spacedBy(Space.md)) {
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
