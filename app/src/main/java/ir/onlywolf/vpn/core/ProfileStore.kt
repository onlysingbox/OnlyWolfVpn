package ir.onlywolf.vpn.core

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray

private val Context.dataStore by preferencesDataStore(name = "profiles")

/** Local-only profile storage (DataStore). Nothing leaves the phone. */
class ProfileStore(private val context: Context) {
    private val profilesKey = stringPreferencesKey("profiles_json")
    private val selectedKey = stringPreferencesKey("selected_id")

    val profiles: Flow<List<Profile>> = context.dataStore.data.map { prefs ->
        val raw = prefs[profilesKey] ?: return@map emptyList()
        runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { Profile.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    val selectedId: Flow<String?> = context.dataStore.data.map { it[selectedKey] }

    suspend fun saveAll(list: List<Profile>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        context.dataStore.edit { it[profilesKey] = arr.toString() }
    }

    suspend fun select(id: String?) {
        context.dataStore.edit { prefs ->
            if (id == null) prefs.remove(selectedKey) else prefs[selectedKey] = id
        }
    }
}
