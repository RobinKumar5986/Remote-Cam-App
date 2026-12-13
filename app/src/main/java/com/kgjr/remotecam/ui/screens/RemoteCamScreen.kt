package com.kgjr.remotecam.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kgjr.remotecam.ui.RemoteCamViewModel
import com.kgjr.remotecam.ui.theme.Radius
import com.kgjr.remotecam.ui.theme.RcColors
import com.kgjr.remotecam.ui.theme.Sizes
import com.kgjr.remotecam.ui.theme.Space

@Composable
fun RemoteCamScreen(viewModel: RemoteCamViewModel, onEnableBluetooth: () -> Unit) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val actions = remember(viewModel) { cameraActions(viewModel) }

    KeepScreenOn(state.isStreaming)

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(RcColors.Background)
            .safeDrawingPadding()
            .padding(Space.lg),
        horizontalArrangement = Arrangement.spacedBy(Space.lg),
    ) {
        Column(
            modifier = Modifier
                .width(Sizes.panelWidth)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Space.lg),
        ) {
            BrandHeader()
            if (state.selected == null) {
                FindCameraPane(
                    state, viewModel::startScan, onEnableBluetooth, viewModel::selectDevice,
                    viewModel::openCamera, viewModel::forgetCamera,
                )
            } else {
                CameraPane(state, actions)
            }
            Spacer(Modifier.size(Space.sm))
        }

        // Frames are collected inside PreviewPane so a new frame redraws only the video, not the panel.
        PreviewPane(state, viewModel.frame, Modifier.weight(1f).fillMaxHeight())
    }
}

private fun cameraActions(viewModel: RemoteCamViewModel) = CameraActions(
    onLeave = viewModel::leaveDevice,
    onRetry = viewModel::retryDevice,
    onReconnectBle = viewModel::reconnectBle,
    onSsidChange = viewModel::onSsidChange,
    onPasswordChange = viewModel::onPasswordChange,
    onRefreshWifi = viewModel::refreshPhoneWifi,
    onSendWifi = viewModel::sendWifi,
    onEditWifi = viewModel::editWifi,
    onCancelEditWifi = viewModel::cancelEditWifi,
    onForgetWifi = viewModel::forgetWifi,
    onResetCamera = viewModel::resetCamera,
    onRebootCamera = viewModel::rebootCamera,
    onStartStream = viewModel::startStream,
    onStopStream = viewModel::stopStream,
    onQualityChange = viewModel::setQuality,
    onLatencyChange = viewModel::setLatency,
    onPictureChange = viewModel::setPicture,
    onPresetSelect = viewModel::applyPicturePreset,
    onResetAll = viewModel::resetAllSettings,
    onConnectRemote = viewModel::connectRemote,
    onDisconnectRemote = viewModel::disconnectRemote,
    onUseMobileDataChange = viewModel::setUseMobileData,
    onSaveForRemote = viewModel::saveForRemote,
    onResetRemoteAccess = viewModel::resetRemoteAccess,
    onSignalViaChange = viewModel::setSignalVia,
    onContinueRemote = viewModel::continueOverInternet,
)

@Composable
private fun BrandHeader() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.md)) {
        Box(
            modifier = Modifier.size(36.dp).clip(Radius.md).background(RcColors.AccentContainer),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(12.dp).clip(Radius.pill).background(RcColors.Accent))
        }
        Column {
            Text("RemoteCam", style = MaterialTheme.typography.headlineSmall, color = RcColors.TextPrimary)
            Text("ESP32 camera · direct P2P stream", style = MaterialTheme.typography.bodySmall, color = RcColors.TextMuted)
        }
    }
}

@Composable
private fun KeepScreenOn(enabled: Boolean) {
    val view = LocalView.current
    DisposableEffect(enabled) {
        view.keepScreenOn = enabled
        onDispose { view.keepScreenOn = false }
    }
}
