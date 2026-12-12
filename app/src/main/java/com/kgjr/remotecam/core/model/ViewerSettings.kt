package com.kgjr.remotecam.core.model

import com.kgjr.remotecam.core.protocol.StreamSettings

enum class StreamProfile(val label: String, val hint: String, val settings: StreamSettings) {
    Smooth("Smooth", "320×240 · fastest", StreamSettings(resolution = "qvga", fps = 25, quality = 12)),
    Balanced("Balanced", "640×480 · light", StreamSettings(resolution = "vga", fps = 20, quality = 22)),
    Sharp("Sharp", "640×480 · detailed", StreamSettings(resolution = "vga", fps = 15, quality = 12)),
    Detail("Detail", "800×600 · slowest", StreamSettings(resolution = "svga", fps = 10, quality = 15)),
}

data class PictureSettings(
    val sharpness: Float = 0f,
    val detail: Float = 0f,
    val denoise: Float = 0f,
    val shadows: Float = 0f,
    val contrast: Float = 1f,
    val brightness: Float = 0f,
    val saturation: Float = 1f,
    val warmth: Float = 0f,
) {
    val usesShader: Boolean
        get() = sharpness > 0.01f || detail > 0.01f || denoise > 0.01f || shadows > 0.01f

    companion object {
        val SharpnessRange = 0f..1f
        val DetailRange = 0f..1f
        val DenoiseRange = 0f..1f
        val ShadowsRange = 0f..1f
        val ContrastRange = 0.6f..1.6f
        val BrightnessRange = -0.3f..0.3f
        val SaturationRange = 0f..2f
        val WarmthRange = -0.3f..0.3f
    }
}

enum class PicturePreset(val label: String, val hint: String, val settings: PictureSettings?) {
    Original("Original", "As sent", PictureSettings()),
    Natural("Natural", "Light cleanup", PictureSettings(sharpness = 0.45f, detail = 0.15f, denoise = 0.15f, contrast = 1.03f, saturation = 1.05f)),
    Crisp("Crisp", "Max sharpness", PictureSettings(sharpness = 0.85f, detail = 0.4f, denoise = 0.1f, contrast = 1.08f, saturation = 1.08f)),
    Vivid("Vivid", "Punchy colour", PictureSettings(sharpness = 0.6f, detail = 0.3f, denoise = 0.1f, contrast = 1.15f, saturation = 1.35f, warmth = 0.04f)),
    LowLight("Low light", "Brighter, less noise", PictureSettings(sharpness = 0.35f, detail = 0.1f, denoise = 0.55f, shadows = 0.5f, contrast = 1.05f, brightness = 0.04f, saturation = 0.95f)),
    Clean("Clean", "Hide compression", PictureSettings(sharpness = 0.3f, detail = 0.05f, denoise = 0.65f, contrast = 1.02f)),
    Custom("Custom", "Your sliders", null);

    companion object {
        val Default = Natural
        val Selectable = entries.filter { it.settings != null }
    }
}
