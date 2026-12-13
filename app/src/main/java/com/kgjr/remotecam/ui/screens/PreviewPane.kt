package com.kgjr.remotecam.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kgjr.remotecam.data.ble.BleLink
import com.kgjr.remotecam.data.stream.LinkStats
import com.kgjr.remotecam.data.stream.StreamStatus
import com.kgjr.remotecam.ui.RemoteCamUiState
import com.kgjr.remotecam.ui.components.EnhancedFrame
import com.kgjr.remotecam.ui.components.OverlayPill
import com.kgjr.remotecam.ui.theme.Radius
import com.kgjr.remotecam.ui.theme.RcColors
import com.kgjr.remotecam.ui.theme.Space
import kotlinx.coroutines.flow.StateFlow

@Composable
fun PreviewPane(state: RemoteCamUiState, frames: StateFlow<Bitmap?>, modifier: Modifier = Modifier) {
    val frame by frames.collectAsStateWithLifecycle()
    var showOriginal by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .clip(Radius.xl)
            .background(RcColors.Preview)
            .border(1.dp, RcColors.Outline, Radius.xl)
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    showOriginal = true
                    tryAwaitRelease()
                    showOriginal = false
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        val current = frame
        if (current != null) {
            EnhancedFrame(current, state.picture, Modifier.fillMaxSize(), enhance = !showOriginal)
        } else {
            Placeholder(state)
        }

        TopBar(state, showOriginal && frame != null, Modifier.align(Alignment.TopStart))
        if (state.stream is StreamStatus.Streaming) {
            StatsBar(state.link, Modifier.align(Alignment.BottomStart))
        }
    }
}

@Composable
private fun TopBar(state: RemoteCamUiState, showingOriginal: Boolean, modifier: Modifier) {
    val stream = state.stream
    Row(
        modifier = modifier.fillMaxWidth().padding(Space.lg),
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (stream) {
            is StreamStatus.Streaming -> {
                val height = state.link.height
                val size = if (height > 0) "${height}p" else stream.resolution.uppercase()
                OverlayPill("LIVE · $size · ${state.fps} fps", dot = RcColors.Live)
                val tags = listOfNotNull(if (state.quality.isAuto) "AUTO" else null, stream.transport.uppercase())
                OverlayPill(tags.joinToString(" · "))
            }
            is StreamStatus.Reconnecting -> OverlayPill("Reconnecting · attempt ${stream.attempt}", dot = RcColors.Warning)
            else -> Unit
        }
        Spacer(Modifier.weight(1f))
        if (showingOriginal) OverlayPill("Original")
    }
}

// Scrolls sideways so every value stays readable on narrow screens instead of being cut off.
@Composable
private fun StatsBar(link: LinkStats, modifier: Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(RcColors.Scrim)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = Space.lg, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(Space.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Stat("Buffer", "${link.bufferMs} ms")
        Stat("Jitter", "${link.jitterMs} ms")
        Stat("Delay", "+${link.queueMs} ms", if (link.queueMs > 400) RcColors.Warning else RcColors.TextPrimary)
        Stat("Loss", "%.1f%%".format(link.lossPercent), if (link.lossPercent > 3f) RcColors.Warning else RcColors.TextPrimary)
        Stat("FEC", "${link.recoveredChunks}")
        Stat("Rate", formatRate(link.kbps))
        Spacer(Modifier.width(Space.md))
        Text("Hold to compare", style = MaterialTheme.typography.labelMedium, color = RcColors.TextMuted, softWrap = false)
    }
}

@Composable
private fun Stat(label: String, value: String, valueColor: Color = RcColors.TextPrimary) {
    Row(horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = RcColors.TextMuted, softWrap = false)
        Text(value, style = MaterialTheme.typography.labelMedium, color = valueColor, softWrap = false)
    }
}

private fun formatRate(kbps: Long) = if (kbps >= 1000) "%.1f Mbps".format(kbps / 1000f) else "$kbps kbps"

@Composable
private fun Placeholder(state: RemoteCamUiState) {
    val (title, body) = placeholderText(state)
    Column(
        modifier = Modifier.widthIn(max = 420.dp).padding(Space.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall, color = RcColors.TextPrimary, textAlign = TextAlign.Center)
        Text(body, style = MaterialTheme.typography.bodyMedium, color = RcColors.TextSecondary, textAlign = TextAlign.Center)
    }
}

private fun placeholderText(state: RemoteCamUiState): Pair<String, String> {
    val stream = state.stream
    return when {
        state.selected == null -> "No camera selected" to "Pick a saved camera, or one nearby, to get started."
        stream is StreamStatus.Error -> "Video ended" to stream.message
        stream is StreamStatus.Connecting -> "Connecting to video" to "Opening a direct link to the camera."
        stream is StreamStatus.Reconnecting -> "Reconnecting" to "The video link dropped. Trying again…"
        stream is StreamStatus.Streaming -> "Waiting for frames" to "The first image is on its way."
        state.videoNote != null -> "Video stopped" to "${state.videoNote} Press Start video to watch again."
        state.remoteOnly && state.cameraReachable == false -> "Camera offline" to "It will show up here as soon as it's back online."
        state.cameraInUse -> "Camera in use" to "Someone else is watching this camera right now. You can watch when they stop."
        state.canShowCamera -> "Camera ready" to "Press Start video to watch."
        state.remoteOnly -> "Reaching the camera" to "Connecting through the internet broker."
        state.bleLink != BleLink.Ready -> "Connecting" to "Talking to the camera over Bluetooth."
        state.showWifiForm -> "Set up WiFi" to "Send your WiFi details so the camera can stream to this phone."
        else -> "Almost there" to "Waiting for the camera to join WiFi."
    }
}
