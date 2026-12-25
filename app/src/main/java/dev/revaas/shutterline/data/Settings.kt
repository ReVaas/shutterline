package dev.revaas.shutterline.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class LocationMode { OFF, WHILE_OPEN, ALWAYS }

data class SavedCamera(val address: String, val name: String, val tag: String? = null)

/**
 * Small local settings store. Stays on the phone (backups are disabled in the
 * manifest). Holds the paired camera's Bluetooth address so we can reconnect.
 */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("shutterline", Context.MODE_PRIVATE)

    private val _locationMode = MutableStateFlow(
        runCatching { LocationMode.valueOf(prefs.getString(KEY_LOCATION, null) ?: "") }.getOrDefault(LocationMode.OFF),
    )
    val locationMode: StateFlow<LocationMode> = _locationMode

    private val _camera = MutableStateFlow(readCamera())
    val camera: StateFlow<SavedCamera?> = _camera

    /** The folder the user chose for imported photos, as a persisted SAF tree URI string. */
    private val _importFolder = MutableStateFlow(prefs.getString(KEY_IMPORT_FOLDER, null))
    val importFolder: StateFlow<String?> = _importFolder

    fun setImportFolder(uri: String?) {
        prefs.edit { if (uri == null) remove(KEY_IMPORT_FOLDER) else putString(KEY_IMPORT_FOLDER, uri) }
        _importFolder.value = uri
    }

    fun setLocationMode(mode: LocationMode) {
        prefs.edit { putString(KEY_LOCATION, mode.name) }
        _locationMode.value = mode
    }

    fun saveCamera(camera: SavedCamera?) {
        prefs.edit {
            if (camera == null) remove(KEY_ADDRESS).remove(KEY_NAME).remove(KEY_TAG)
            else putString(KEY_ADDRESS, camera.address).putString(KEY_NAME, camera.name).putString(KEY_TAG, camera.tag)
        }
        _camera.value = camera
    }

    private fun readCamera(): SavedCamera? {
        val address = prefs.getString(KEY_ADDRESS, null) ?: return null
        return SavedCamera(address, prefs.getString(KEY_NAME, null) ?: "Camera", prefs.getString(KEY_TAG, null))
    }

    private companion object {
        const val KEY_LOCATION = "location_mode"
        const val KEY_ADDRESS = "camera_address"
        const val KEY_NAME = "camera_name"
        const val KEY_TAG = "camera_tag"
        const val KEY_IMPORT_FOLDER = "import_folder_uri"
    }
}
