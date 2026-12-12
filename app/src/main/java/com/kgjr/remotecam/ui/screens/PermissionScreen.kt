package com.kgjr.remotecam.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kgjr.remotecam.ui.components.Hint
import com.kgjr.remotecam.ui.components.PrimaryButton
import com.kgjr.remotecam.ui.components.RcCard
import com.kgjr.remotecam.ui.theme.RcColors

@Composable
fun PermissionScreen(denied: Boolean, onRequest: () -> Unit, onOpenSettings: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize().background(RcColors.Background),
        contentAlignment = Alignment.Center,
    ) {
        RcCard(modifier = Modifier.widthIn(max = 460.dp)) {
            Text("Allow Bluetooth access", style = MaterialTheme.typography.headlineSmall, color = RcColors.TextPrimary)
            Hint(
                "RemoteCam uses Bluetooth to find your camera and send it your WiFi details. " +
                    "Location lets the app fill in your current WiFi name for you."
            )
            if (denied) {
                Hint("Permission was denied. Turn it on in the app settings.", RcColors.Warning)
                PrimaryButton("Open app settings", onOpenSettings, Modifier.fillMaxWidth())
            } else {
                PrimaryButton("Allow", onRequest, Modifier.fillMaxWidth())
            }
        }
    }
}
