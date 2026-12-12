package com.kgjr.remotecam.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kgjr.remotecam.ui.RemoteCamViewModel
import com.kgjr.remotecam.ui.theme.RcColors

@Composable
fun RemoteCamScreen(viewModel: RemoteCamViewModel, onEnableBluetooth: () -> Unit) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val frame by viewModel.frame.collectAsStateWithLifecycle()

    KeepScreenOn(state.isStreaming)

    val actions = CameraActions(
        onLeave = viewModel::leaveDevice,
        onRetry = viewModel::retryDevice,
        onReconnectBle = viewModel::reconnectBle,
        onSsidChange = viewModel::onSsidChange,
        onPasswordChange = viewModel::onPasswordChange,
        onUsePhoneWifi = viewModel::usePhoneWifi,
        onSendWifi = viewModel::sendWifi,
        onEditWifi = viewModel::editWifi,
        onCancelEditWifi = viewModel::cancelEditWifi,
        onForgetWifi = viewModel::forgetWifi,
        onStartStream = viewModel::startStream,
        onStopStream = viewModel::stopStream,
        onProfileChange = viewModel::setProfile,
        onPictureChange = viewModel::setPicture,
        onPresetSelect = viewModel::applyPicturePreset,
        onResetAll = viewModel::resetAllSettings,
    )

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(RcColors.Background)
            .safeDrawingPadding()
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(
            modifier = Modifier
                .width(360.dp)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AppHeader()
            if (state.selected == null) {
                FindCameraPane(state, viewModel::startScan, onEnableBluetooth, viewModel::selectDevice)
            } else {
                CameraPane(state, actions)
            }
        }

        PreviewPane(state, frame, Modifier.weight(1f).fillMaxHeight())
    }
}

@Composable
private fun AppHeader() {
    Column {
        Text("RemoteCam", style = MaterialTheme.typography.headlineSmall, color = RcColors.TextPrimary)
        Text("ESP32 camera · direct stream", style = MaterialTheme.typography.bodySmall, color = RcColors.TextMuted)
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
