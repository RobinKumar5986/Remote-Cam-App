package com.kgjr.remotecam.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kgjr.remotecam.data.ble.BleLink
import com.kgjr.remotecam.data.stream.StreamStatus
import com.kgjr.remotecam.ui.RemoteCamUiState
import com.kgjr.remotecam.ui.components.EnhancedFrame
import com.kgjr.remotecam.ui.components.StatusPill
import com.kgjr.remotecam.ui.theme.RcColors

@Composable
fun PreviewPane(state: RemoteCamUiState, frame: Bitmap?, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(18.dp)
    var showOriginal by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .clip(shape)
            .background(RcColors.Preview)
            .border(1.dp, RcColors.Outline, shape)
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    showOriginal = true
                    tryAwaitRelease()
                    showOriginal = false
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        if (frame != null) {
            EnhancedFrame(frame, state.picture, Modifier.fillMaxSize(), enhance = !showOriginal)
            if (showOriginal) {
                StatusPill(
                    text = "ORIGINAL",
                    color = RcColors.TextSecondary,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
                )
            }
        } else {
            Placeholder(state)
        }

        val stream = state.stream
        if (stream is StreamStatus.Reconnecting) {
            StatusPill(
                text = "RECONNECTING · attempt ${stream.attempt}",
                color = RcColors.Warning,
                modifier = Modifier.align(Alignment.TopStart).padding(16.dp),
            )
        }
        if (stream is StreamStatus.Streaming) {
            StatusPill(
                text = "LIVE · ${stream.resolution.uppercase()} · ${stream.transport.uppercase()} · ${state.fps} fps",
                color = RcColors.Live,
                modifier = Modifier.align(Alignment.TopStart).padding(16.dp),
            )
        }
    }
}

@Composable
private fun Placeholder(state: RemoteCamUiState) {
    val (title, body) = placeholderText(state)
    Column(
        modifier = Modifier.widthIn(max = 420.dp).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall, color = RcColors.TextPrimary, textAlign = TextAlign.Center)
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = RcColors.TextSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

private fun placeholderText(state: RemoteCamUiState): Pair<String, String> = when {
    state.selected == null -> "No camera selected" to "Pick your RemoteCam from the list to get started."
    state.bleLink != BleLink.Ready -> "Connecting" to "Talking to the camera over Bluetooth."
    state.showWifiForm -> "Set up WiFi" to "Send your WiFi details so the camera can stream to this phone."
    state.stream is StreamStatus.Connecting -> "Connecting to video" to "Opening a direct link to the camera."
    state.stream is StreamStatus.Reconnecting -> "Reconnecting" to "The video link dropped. Trying again…"
    state.stream is StreamStatus.Streaming -> "Waiting for frames" to "The first image is on its way."
    state.device?.isReachable == true -> "Camera ready" to "Press Start video to watch."
    else -> "Almost there" to "Waiting for the camera to join WiFi."
}
