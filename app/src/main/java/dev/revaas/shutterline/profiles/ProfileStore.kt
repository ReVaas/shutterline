package dev.revaas.shutterline.profiles

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Saves profiles as JSON in the app's own storage. Unlimited profiles; the list is kept in
 * memory as a [StateFlow] and written to disk on every change.
 */
class ProfileStore(context: Context) {
    private val file = File(context.filesDir, "profiles.json")

    private val _profiles = MutableStateFlow<List<Profile>>(emptyList())
    val profiles: StateFlow<List<Profile>> = _profiles

    init {
        _profiles.value = runCatching { read() }.getOrDefault(emptyList())
    }

    suspend fun add(profile: Profile) = mutate { it + profile }
    suspend fun update(profile: Profile) = mutate { list -> list.map { if (it.id == profile.id) profile else it } }
    suspend fun delete(id: String) = mutate { list -> list.filterNot { it.id == id } }
    suspend fun duplicate(id: String) = mutate { list ->
        val original = list.firstOrNull { it.id == id } ?: return@mutate list
        list + original.copy(id = java.util.UUID.randomUUID().toString(), name = "${original.name} copy")
    }

    private suspend fun mutate(change: (List<Profile>) -> List<Profile>) = withContext(Dispatchers.IO) {
        val next = change(_profiles.value)
        _profiles.value = next
        write(next)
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
        file.writeText(array.toString())
    }

    private fun read(): List<Profile> {
        if (!file.exists()) return emptyList()
        val array = JSONArray(file.readText())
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
