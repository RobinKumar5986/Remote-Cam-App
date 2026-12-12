package com.kgjr.remotecam.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kgjr.remotecam.ui.components.PrimaryButton
import com.kgjr.remotecam.ui.theme.RcColors

@Composable
fun PermissionScreen(denied: Boolean, onRequest: () -> Unit, onOpenSettings: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize().background(RcColors.Background),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 460.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Allow Bluetooth access", style = MaterialTheme.typography.headlineSmall, color = RcColors.TextPrimary)
            Text(
                "RemoteCam uses Bluetooth to find your camera and send it your WiFi details. " +
                    "Location lets the app fill in your current WiFi name for you.",
                style = MaterialTheme.typography.bodyMedium,
                color = RcColors.TextSecondary,
            )
            if (denied) {
                PrimaryButton("Open app settings", onOpenSettings)
            } else {
                PrimaryButton("Allow", onRequest)
            }
        }
    }
}
