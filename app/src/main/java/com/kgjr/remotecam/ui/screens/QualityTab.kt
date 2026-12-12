package com.kgjr.remotecam.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import com.kgjr.remotecam.core.model.LatencyMode
import com.kgjr.remotecam.core.model.QualityChoice
import com.kgjr.remotecam.ui.RemoteCamUiState
import com.kgjr.remotecam.ui.components.ChoiceGrid
import com.kgjr.remotecam.ui.components.Hint
import com.kgjr.remotecam.ui.components.RcCard
import com.kgjr.remotecam.ui.components.StatusChip
import com.kgjr.remotecam.ui.components.Tone
import com.kgjr.remotecam.ui.theme.Space

@Composable
fun QualityTab(state: RemoteCamUiState, actions: CameraActions) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.lg)) {
        RcCard("Resolution", trailing = { StatusChip("Sending ${state.activeLevel}", Tone.Info) }) {
            Hint(
                if (state.quality.isAuto) "Auto picks the best quality the link can carry and adds error correction when packets are lost."
                else "Fixed at ${state.quality.label}. Error correction still switches on when packets are lost."
            )
            ChoiceGrid(
                items = QualityChoice.entries,
                selected = state.quality,
                label = { it.label },
                hint = { it.hint },
                onClick = actions.onQualityChange,
            )
        }

        RcCard("Latency") {
            Hint("A bigger buffer hides network hiccups but adds delay.")
            ChoiceGrid(
                items = LatencyMode.entries,
                selected = state.latency,
                label = { it.label },
                hint = { it.hint },
                onClick = actions.onLatencyChange,
                columns = 1,
            )
        }
    }
}
