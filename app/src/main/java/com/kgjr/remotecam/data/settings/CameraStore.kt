package com.kgjr.remotecam.data.settings

import android.content.Context
import androidx.core.content.edit
import com.kgjr.remotecam.core.model.SavedCamera
import org.json.JSONArray

class CameraStore(context: Context) {

    private val prefs = context.getSharedPreferences("saved_cameras", Context.MODE_PRIVATE)

    fun all(): List<SavedCamera> {
        val raw = prefs.getString(KEY_CAMERAS, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { SavedCamera.fromJson(array.getJSONObject(it)) }
    }

    fun save(camera: SavedCamera): List<SavedCamera> = write(all().filterNot { it.id == camera.id } + camera)

    fun remove(id: String): List<SavedCamera> = write(all().filterNot { it.id == id })

    private fun write(cameras: List<SavedCamera>): List<SavedCamera> {
        val array = JSONArray().apply { cameras.forEach { put(it.toJson()) } }
        prefs.edit { putString(KEY_CAMERAS, array.toString()) }
        return cameras
    }

    private companion object {
        const val KEY_CAMERAS = "cameras"
    }
}
