package com.kgjr.remotecam.data.settings

import android.content.Context
import androidx.core.content.edit
import com.kgjr.remotecam.core.model.PicturePreset
import com.kgjr.remotecam.core.model.PictureSettings
import com.kgjr.remotecam.core.model.ScannedDevice
import com.kgjr.remotecam.core.model.LatencyMode
import com.kgjr.remotecam.core.model.QualityChoice

class ViewerSettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences("viewer_settings", Context.MODE_PRIVATE)

    fun loadQuality(): QualityChoice = enumOrDefault(KEY_QUALITY, QualityChoice.Auto)

    fun saveQuality(choice: QualityChoice) = prefs.edit { putString(KEY_QUALITY, choice.name) }

    fun loadLatency(): LatencyMode = enumOrDefault(KEY_LATENCY, LatencyMode.Balanced)

    fun saveLatency(mode: LatencyMode) = prefs.edit { putString(KEY_LATENCY, mode.name) }

    fun loadPreset(): PicturePreset = enumOrDefault(KEY_PRESET, PicturePreset.Default)

    fun loadPicture(): PictureSettings {
        val d = PicturePreset.Default.settings ?: PictureSettings()
        if (!prefs.contains(KEY_SHARPNESS)) return d
        return PictureSettings(
            sharpness = prefs.getFloat(KEY_SHARPNESS, d.sharpness),
            detail = prefs.getFloat(KEY_DETAIL, d.detail),
            denoise = prefs.getFloat(KEY_DENOISE, d.denoise),
            shadows = prefs.getFloat(KEY_SHADOWS, d.shadows),
            contrast = prefs.getFloat(KEY_CONTRAST, d.contrast),
            brightness = prefs.getFloat(KEY_BRIGHTNESS, d.brightness),
            saturation = prefs.getFloat(KEY_SATURATION, d.saturation),
            warmth = prefs.getFloat(KEY_WARMTH, d.warmth),
        )
    }

    fun savePicture(preset: PicturePreset, p: PictureSettings) = prefs.edit {
        putString(KEY_PRESET, preset.name)
        putFloat(KEY_SHARPNESS, p.sharpness)
        putFloat(KEY_DETAIL, p.detail)
        putFloat(KEY_DENOISE, p.denoise)
        putFloat(KEY_SHADOWS, p.shadows)
        putFloat(KEY_CONTRAST, p.contrast)
        putFloat(KEY_BRIGHTNESS, p.brightness)
        putFloat(KEY_SATURATION, p.saturation)
        putFloat(KEY_WARMTH, p.warmth)
    }

    fun loadLastDevice(): ScannedDevice? {
        val address = prefs.getString(KEY_LAST_ADDRESS, null) ?: return null
        return ScannedDevice(address, prefs.getString(KEY_LAST_NAME, null) ?: address, 0)
    }

    fun saveLastDevice(device: ScannedDevice) = prefs.edit {
        putString(KEY_LAST_ADDRESS, device.address)
        putString(KEY_LAST_NAME, device.name)
    }

    fun clear() {
        val last = loadLastDevice()
        prefs.edit { clear() }
        last?.let { saveLastDevice(it) }
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(key: String, default: T): T =
        runCatching { enumValueOf<T>(prefs.getString(key, null) ?: "") }.getOrDefault(default)

    private companion object {
        const val KEY_QUALITY = "quality"
        const val KEY_LATENCY = "latency"
        const val KEY_PRESET = "picture_preset"
        const val KEY_SHARPNESS = "sharpness"
        const val KEY_DETAIL = "detail"
        const val KEY_DENOISE = "denoise"
        const val KEY_SHADOWS = "shadows"
        const val KEY_CONTRAST = "contrast"
        const val KEY_BRIGHTNESS = "brightness"
        const val KEY_SATURATION = "saturation"
        const val KEY_WARMTH = "warmth"
        const val KEY_LAST_ADDRESS = "last_device_address"
        const val KEY_LAST_NAME = "last_device_name"
    }
}
