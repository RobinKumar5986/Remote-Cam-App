package com.kgjr.remotecam.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import com.kgjr.remotecam.core.model.PicturePreset
import com.kgjr.remotecam.core.model.PictureSettings
import com.kgjr.remotecam.ui.RemoteCamUiState
import com.kgjr.remotecam.ui.components.ChoiceGrid
import com.kgjr.remotecam.ui.components.Hint
import com.kgjr.remotecam.ui.components.QuietButton
import com.kgjr.remotecam.ui.components.RcCard
import com.kgjr.remotecam.ui.components.SectionLabel
import com.kgjr.remotecam.ui.components.SettingSlider
import com.kgjr.remotecam.ui.components.StatusChip
import com.kgjr.remotecam.ui.components.Tone
import com.kgjr.remotecam.ui.components.isGpuEnhanceSupported
import com.kgjr.remotecam.ui.theme.RcColors
import com.kgjr.remotecam.ui.theme.Space

@Composable
fun PictureTab(state: RemoteCamUiState, actions: CameraActions) {
    val picture = state.picture
    val change = actions.onPictureChange

    Column(verticalArrangement = Arrangement.spacedBy(Space.lg)) {
        RcCard("Presets", trailing = { if (state.picturePreset == PicturePreset.Custom) StatusChip("Custom", Tone.Info) }) {
            Hint("Applied on this phone only. Hold the video to compare with the original.")
            ChoiceGrid(
                items = PicturePreset.Selectable,
                selected = state.picturePreset,
                label = { it.label },
                hint = { it.hint },
                onClick = actions.onPresetSelect,
            )
        }

        RcCard("Adjust") {
            SectionLabel("Detail")
            if (isGpuEnhanceSupported) {
                SettingSlider("Sharpness", picture.sharpness, PictureSettings.SharpnessRange) { change(picture.copy(sharpness = it)) }
                SettingSlider("Detail", picture.detail, PictureSettings.DetailRange) { change(picture.copy(detail = it)) }
                SettingSlider("Noise reduction", picture.denoise, PictureSettings.DenoiseRange) { change(picture.copy(denoise = it)) }
                SettingSlider("Shadows", picture.shadows, PictureSettings.ShadowsRange) { change(picture.copy(shadows = it)) }
            } else {
                Hint("Sharpness, detail, noise reduction and shadows need Android 13 or newer.", RcColors.TextMuted)
            }

            SectionLabel("Colour")
            SettingSlider("Contrast", picture.contrast, PictureSettings.ContrastRange) { change(picture.copy(contrast = it)) }
            SettingSlider("Brightness", picture.brightness, PictureSettings.BrightnessRange) { change(picture.copy(brightness = it)) }
            SettingSlider("Saturation", picture.saturation, PictureSettings.SaturationRange) { change(picture.copy(saturation = it)) }
            SettingSlider("Warmth", picture.warmth, PictureSettings.WarmthRange) { change(picture.copy(warmth = it)) }
        }

        QuietButton("Reset all settings", actions.onResetAll, Tone.Danger)
    }
}
