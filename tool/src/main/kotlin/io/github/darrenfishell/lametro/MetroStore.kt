package io.github.darrenfishell.lametro

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import io.github.darrenfishell.lametro.data.MetroIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Process-wide holder for the bundled data, so every screen shares one parsed copy. */
object MetroStore {
    private val mutex = Mutex()
    private var index: MetroIndex? = null

    suspend fun index(readAsset: (String) -> ByteArray): MetroIndex = mutex.withLock {
        index ?: withContext(Dispatchers.Default) { MetroIndex.parse(readAsset("metro.json")) }.also { index = it }
    }

    fun loaded(): MetroIndex? = index
}

class MetroPrefs(private val dataStore: DataStore<Preferences>) {
    private val savedKey = stringSetPreferencesKey("saved_stations")
    private val lastKey = stringPreferencesKey("last_station")
    private val mapStyleKey = stringPreferencesKey("map_style")
    private val locationOnKey = booleanPreferencesKey("location_on")
    private val favoriteLinesKey = stringSetPreferencesKey("favorite_lines")
    private val mapShowAllLinesKey = booleanPreferencesKey("map_show_all_lines")
    private val proxyInstallIdKey = stringPreferencesKey("proxy_install_id")
    private val proxyTokenKey = stringPreferencesKey("proxy_token")

    data class Snapshot(
        val saved: Set<String>,
        val lastStation: String?,
        val mapStyle: String?,
        val locationOn: Boolean,
        val favoriteLines: Set<String>,
        /** When true (and favorites exist), the map draws every line instead of only favorites. */
        val mapShowAllLines: Boolean,
        val proxyInstallId: String? = null,
        val proxyToken: String? = null,
    )

    suspend fun read(): Snapshot {
        val prefs = dataStore.data.first()
        // Antenna is opt-in: unset means off, so a granted permission alone does not turn locating on.
        return Snapshot(
            saved = prefs[savedKey].orEmpty(),
            lastStation = prefs[lastKey],
            mapStyle = prefs[mapStyleKey],
            locationOn = prefs[locationOnKey] == true,
            favoriteLines = prefs[favoriteLinesKey].orEmpty(),
            mapShowAllLines = prefs[mapShowAllLinesKey] == true,
            proxyInstallId = prefs[proxyInstallIdKey],
            proxyToken = prefs[proxyTokenKey],
        )
    }

    suspend fun setSaved(ids: Set<String>) = dataStore.edit { it[savedKey] = ids }
    suspend fun setLastStation(id: String) = dataStore.edit { it[lastKey] = id }
    suspend fun setMapStyle(style: String) = dataStore.edit { it[mapStyleKey] = style }

    suspend fun setLocationOn(on: Boolean) = dataStore.edit { it[locationOnKey] = on }

    suspend fun setFavoriteLines(ids: Set<String>) = dataStore.edit { it[favoriteLinesKey] = ids }

    suspend fun setMapShowAllLines(showAll: Boolean) = dataStore.edit { it[mapShowAllLinesKey] = showAll }

    suspend fun setProxyToken(installId: String, token: String) = dataStore.edit {
        it[proxyInstallIdKey] = installId
        it[proxyTokenKey] = token
    }

    suspend fun clearProxyToken() = dataStore.edit {
        it.remove(proxyInstallIdKey)
        it.remove(proxyTokenKey)
    }
}
