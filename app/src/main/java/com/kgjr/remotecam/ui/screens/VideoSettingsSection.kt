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
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.kgjr.remotecam.core.model.PicturePreset
import com.kgjr.remotecam.core.model.PictureSettings
import com.kgjr.remotecam.core.model.StreamProfile
import com.kgjr.remotecam.ui.components.PanelSection
import com.kgjr.remotecam.ui.components.QuietButton
import com.kgjr.remotecam.ui.components.isGpuEnhanceSupported
import com.kgjr.remotecam.ui.theme.RcColors
import kotlin.math.roundToInt

@Composable
fun VideoSettingsSection(
    profile: StreamProfile,
    preset: PicturePreset,
    picture: PictureSettings,
    onProfileChange: (StreamProfile) -> Unit,
    onPresetSelect: (PicturePreset) -> Unit,
    onPictureChange: (PictureSettings) -> Unit,
    onResetAll: () -> Unit,
) {
    PanelSection("Video quality") {
        Hint("What the camera sends. Smaller frames travel faster.")
        ChipGrid(StreamProfile.entries, selected = profile, label = { it.label }, hint = { it.hint }, onClick = onProfileChange)
    }

    PanelSection("Picture") {
        Hint("Applied on this phone only. Hold the video to compare with the original.")
        ChipGrid(
            items = PicturePreset.Selectable,
            selected = preset,
            label = { it.label },
            hint = { it.hint },
            onClick = onPresetSelect,
        )
        if (preset == PicturePreset.Custom) {
            Text("Custom", style = MaterialTheme.typography.labelMedium, color = RcColors.Accent)
        }

        if (isGpuEnhanceSupported) {
            SettingSlider("Sharpness", picture.sharpness, PictureSettings.SharpnessRange) {
                onPictureChange(picture.copy(sharpness = it))
            }
            SettingSlider("Detail", picture.detail, PictureSettings.DetailRange) {
                onPictureChange(picture.copy(detail = it))
            }
            SettingSlider("Noise reduction", picture.denoise, PictureSettings.DenoiseRange) {
                onPictureChange(picture.copy(denoise = it))
            }
            SettingSlider("Shadows", picture.shadows, PictureSettings.ShadowsRange) {
                onPictureChange(picture.copy(shadows = it))
            }
        } else {
            Hint("Sharpness, detail, noise reduction and shadows need Android 13 or newer.")
        }
        SettingSlider("Contrast", picture.contrast, PictureSettings.ContrastRange) {
            onPictureChange(picture.copy(contrast = it))
        }
        SettingSlider("Brightness", picture.brightness, PictureSettings.BrightnessRange) {
            onPictureChange(picture.copy(brightness = it))
        }
        SettingSlider("Saturation", picture.saturation, PictureSettings.SaturationRange) {
            onPictureChange(picture.copy(saturation = it))
        }
        SettingSlider("Warmth", picture.warmth, PictureSettings.WarmthRange) {
            onPictureChange(picture.copy(warmth = it))
        }

        QuietButton("Reset all settings", onResetAll, color = RcColors.Danger)
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = RcColors.TextSecondary)
}

@Composable
private fun <T> ChipGrid(
    items: List<T>,
    selected: T,
    label: (T) -> String,
    hint: (T) -> String,
    onClick: (T) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { item ->
                    Chip(label(item), hint(item), item == selected, { onClick(item) }, Modifier.weight(1f))
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Chip(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(if (selected) RcColors.AccentContainer else RcColors.Surface)
            .border(1.dp, if (selected) RcColors.Accent else RcColors.Outline, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = RcColors.TextPrimary)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = RcColors.TextSecondary)
    }
}

@Composable
private fun SettingSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = RcColors.TextSecondary, modifier = Modifier.weight(1f))
            Text("${(value * 100).roundToInt()}", style = MaterialTheme.typography.labelMedium, color = RcColors.TextPrimary)
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = RcColors.Accent,
                activeTrackColor = RcColors.Accent,
                inactiveTrackColor = RcColors.Outline,
            ),
        )
    }
}
