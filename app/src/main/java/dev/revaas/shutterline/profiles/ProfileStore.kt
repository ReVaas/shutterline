package dev.revaas.shutterline.profiles

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Saves profiles as JSON in the app's own storage. Unlimited profiles; the list is kept in
 * memory as a [StateFlow] and written to disk on every change.
 */
class ProfileStore(context: Context) {
    private val file = SafeFile(File(context.filesDir, "profiles.json"))
    private val saving = Mutex()
    /** False if the saved file couldn't even be read; saving then would replace it. */
    private var loaded = false

    private val _profiles = MutableStateFlow<List<Profile>>(emptyList())
    val profiles: StateFlow<List<Profile>> = _profiles

    private val _problem = MutableStateFlow<String?>(null)
    /** What went wrong with loading or saving, for the user, or null. */
    val problem: StateFlow<String?> = _problem

    init {
        try {
            _profiles.value = file.read(::parse).orEmpty()
            loaded = true
            if (_profiles.value.isEmpty() && file.hasDamagedCopy) {
                _problem.value = "Your saved profiles couldn't be read. The file was set aside, not deleted. You can still make new profiles."
            }
        } catch (e: Exception) {
            _problem.value = "Your saved profiles couldn't be opened, so changes are off to protect them. Restart Shutterline to try again."
        }
    }

    suspend fun add(profile: Profile) = mutate { it + profile }
    suspend fun update(profile: Profile) = mutate { list -> list.map { if (it.id == profile.id) profile else it } }
    suspend fun delete(id: String) = mutate { list -> list.filterNot { it.id == id } }
    suspend fun duplicate(id: String) = mutate { list ->
        val original = list.firstOrNull { it.id == id } ?: return@mutate list
        list + original.copy(id = java.util.UUID.randomUUID().toString(), name = "${original.name} copy")
    }

    private suspend fun mutate(change: (List<Profile>) -> List<Profile>) = withContext(Dispatchers.IO) {
        saving.withLock {
            if (!loaded) return@withLock
            val next = change(_profiles.value)
            try {
                write(next)
                _profiles.value = next
                _problem.value = null
            } catch (e: Exception) {
                _problem.value = "That change wasn't saved: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    private fun write(profiles: List<Profile>) {
        val array = JSONArray()
        for (p in profiles) {
            val values = JSONObject()
            p.values.forEach { (k, v) -> values.put(k, v) }
            array.put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("note", p.note)
                    .put("values", values),
            )
        }
        file.write(array.toString())
    }

    private fun parse(text: String): List<Profile> {
        val array = JSONArray(text)
        return (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            val valuesObj = o.optJSONObject("values") ?: JSONObject()
            val values = valuesObj.keys().asSequence().associateWith { valuesObj.getInt(it) }
            Profile(
                id = o.optString("id"),
                name = o.optString("name"),
                note = o.optString("note"),
                values = values,
            )
        }
    }
}
