package com.kgjr.remotecam.core.model

import com.kgjr.remotecam.core.protocol.StreamSettings

data class QualityLevel(val label: String, val settings: StreamSettings)

object QualityLadder {
    // Ordered low → high. Auto walks these steps; neighbouring steps differ in JPEG quality or fps before resolution.
    val steps = listOf(
        QualityLevel("120p", StreamSettings(resolution = "qqvga", fps = 12, quality = 20)),
        QualityLevel("120p", StreamSettings(resolution = "qqvga", fps = 15, quality = 14)),
        QualityLevel("180p", StreamSettings(resolution = "hqvga", fps = 15, quality = 18)),
        QualityLevel("180p", StreamSettings(resolution = "hqvga", fps = 20, quality = 12)),
        QualityLevel("240p", StreamSettings(resolution = "qvga", fps = 15, quality = 20)),
        QualityLevel("240p", StreamSettings(resolution = "qvga", fps = 20, quality = 12)),
        QualityLevel("320p", StreamSettings(resolution = "hvga", fps = 20, quality = 15)),
        QualityLevel("480p", StreamSettings(resolution = "vga", fps = 20, quality = 22)),
        QualityLevel("480p", StreamSettings(resolution = "vga", fps = 20, quality = 14)),
        QualityLevel("600p", StreamSettings(resolution = "svga", fps = 15, quality = 16)),
        QualityLevel("720p", StreamSettings(resolution = "hd", fps = 12, quality = 16)),
    )

    val fullHd = QualityLevel("1080p", StreamSettings(resolution = "fhd", fps = 5, quality = 18))

    const val AUTO_START_STEP = 7
    const val REMOTE_START_STEP = 5
    const val REMOTE_MAX_STEP = 7
}

enum class QualityChoice(val label: String, val hint: String, private val step: Int?) {
    Auto("Auto", "Adapts to the link", null),
    P120("120p", "Weakest links", 1),
    P180("180p", "Very light", 3),
    P240("240p", "Fastest", 5),
    P320("320p", "Light", 6),
    P480("480p", "Balanced", 8),
    P600("600p", "Sharper", 9),
    P720("720p", "HD, ~12 fps", 10),
    P1080("1080p", "Full HD, ~5 fps", null);

    val isAuto: Boolean get() = this == Auto

    val fixedLevel: QualityLevel?
        get() = when {
            this == P1080 -> QualityLadder.fullHd
            step != null -> QualityLadder.steps[step]
            else -> null
        }
}

enum class LatencyMode(
    val label: String,
    val hint: String,
    val minBufferMs: Long,
    val maxBufferMs: Long,
    val jitterCoverage: Float,
) {
    Low("Low", "Instant, may stutter", 0, 200, 0.5f),
    Balanced("Balanced", "Smooth, ~0.05–0.3 s", 40, 300, 1.0f),
    Smooth("Smooth", "Very smooth, 1–2 s", 1_000, 2_000, 2f),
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
