package io.github.darrenfishell.lametro

import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.callRemoteServiceMethod
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.shared.getOrNull
import io.github.darrenfishell.lametro.data.MetroIndex
import io.github.darrenfishell.lametro.data.stationRouteAndStopIds
import io.github.darrenfishell.lametro.proxy.ProxyAuthException
import io.github.darrenfishell.lametro.proxy.ProxyClient
import io.github.darrenfishell.lametro.proxy.StationLiveSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

enum class Mode { Home, Station, Map, Alerts }

enum class MapStyle { Diagram, Geographic }

enum class FetchState { Idle, Loading, Ok, Failed }

data class LatLon(val lat: Double, val lon: Double)

data class NearestStation(val stationId: String, val meters: Double)

data class HomeUiState(
    val index: MetroIndex? = null,
    val loadError: String? = null,
    val mode: Mode = Mode.Home,
    val stationId: String? = null,
    val stationReason: String = "",
    /**
     * When the station was opened from a line list, that line id — Back returns there.
     * Null means Back goes to Home (map / picker / landing).
     */
    val stationOriginLineId: String? = null,
    /** Whether the OS has granted fine location to this tool. */
    val permissionGranted: Boolean = false,
    /** The antenna toggle: permission granted and not switched off by the user. */
    val locationOn: Boolean = false,
    val locating: Boolean = false,
    val nearest: NearestStation? = null,
    /** Show every line on the landing page even when a nearest station could narrow them down. */
    val allLines: Boolean = false,
    val saved: Set<String> = emptySet(),
    /** Line ids starred from a line’s station list; empty means no map filter. */
    val favoriteLines: Set<String> = emptySet(),
    /** When favorites exist, false = map shows only favorites; true = full network. */
    val mapShowAllLines: Boolean = false,
    val mapStyle: MapStyle = MapStyle.Diagram,
    val myLocation: LatLon? = null,
    val liveStationId: String? = null,
    val liveSnapshot: StationLiveSnapshot? = null,
    val liveState: FetchState = FetchState.Idle,
    val now: Instant = Instant.now(),
)

private val LIVE_STALE_AFTER: Duration = Duration.ofSeconds(60)

class HomeViewModel(
    private val readAsset: (String) -> ByteArray,
    private val prefs: MetroPrefs,
    private val proxy: ProxyClient = ProxyClient(),
) : LightViewModel<Unit>() {
    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    private var permissionGranted = false
    /** User's antenna choice; defaults off until they turn it on. */
    private var locationWanted = false
    private var prefsLoaded = false
    private var proxyToken: String? = null
    private var locateJob: Job? = null
    /** Renews [RequestLocationUpdates] while the antenna is on (SDK ~30s lease). */
    private var locationLeaseJob: Job? = null
    private var tickJob: Job? = null
    private var liveJob: Job? = null

    init {
        viewModelScope.launch {
            val index = runCatching { MetroStore.index(readAsset) }.getOrElse {
                _state.update { s -> s.copy(loadError = "Could not load Metro data.") }
                return@launch
            }
            val saved = prefs.read()
            proxyToken = saved.proxyToken
            _state.update {
                it.copy(
                    index = index,
                    saved = saved.saved,
                    favoriteLines = saved.favoriteLines,
                    mapShowAllLines = saved.mapShowAllLines,
                    mapStyle = if (saved.mapStyle == MapStyle.Geographic.name) MapStyle.Geographic else MapStyle.Diagram,
                    stationId = it.stationId ?: saved.lastStation?.takeIf { id -> index.station(id) != null },
                    stationReason = if (saved.lastStation != null) "Last viewed" else it.stationReason,
                )
            }
            locationWanted = saved.locationOn
            prefsLoaded = true
            syncLocation()
        }
    }

    /** Re-read prefs after nested screens (e.g. starring a line) may have changed them. */
    fun reloadPrefs() {
        viewModelScope.launch {
            val saved = prefs.read()
            _state.update {
                it.copy(
                    saved = saved.saved,
                    favoriteLines = saved.favoriteLines,
                    mapShowAllLines = saved.mapShowAllLines,
                )
            }
        }
    }

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        tickJob?.cancel()
        tickJob = viewModelScope.launch {
            while (isActive) {
                _state.update { it.copy(now = Instant.now()) }
                delay(20.seconds)
            }
        }
        refreshLiveIfStale()
    }

    override fun onScreenHide(screen: SimpleLightScreen<Unit>) {
        super.onScreenHide(screen)
        tickJob?.cancel()
    }

    /** Called whenever the screen resumes, since the permission dialog or system settings may have changed it. */
    fun onPermission(granted: Boolean) {
        permissionGranted = granted
        _state.update { it.copy(permissionGranted = granted) }
        syncLocation()
    }

    /** The antenna button. Turning it on is a no-op until the permission has been granted. */
    fun setLocationWanted(wanted: Boolean) {
        locationWanted = wanted
        viewModelScope.launch { prefs.setLocationOn(wanted) }
        if (wanted) {
            // Fresh locate each time the user turns the antenna on (failed passes used to stick).
            stopLocationSession(clearState = true)
        }
        syncLocation()
    }

    /** Makes the antenna state and the cached fix agree with permission and the user's choice. */
    private fun syncLocation() {
        if (!prefsLoaded) return
        val wanted = permissionGranted && locationWanted
        if (!wanted) {
            stopLocationSession(clearState = true)
            return
        }
        // Already have a fix, or a locate pass in flight — don't restart.
        if (locateJob?.isActive == true) return
        if (_state.value.locationOn && _state.value.myLocation != null) return
        startLocationSession()
    }

    private fun stopLocationSession(clearState: Boolean) {
        locateJob?.cancel()
        locateJob = null
        locationLeaseJob?.cancel()
        locationLeaseJob = null
        viewModelScope.launch(NonCancellable) {
            callRemoteServiceMethod(LightServiceMethod.ReleaseLocationUpdates, Unit)
        }
        if (clearState) {
            _state.update { it.copy(locationOn = false, locating = false, myLocation = null, nearest = null) }
        }
    }

    /**
     * Matches the SDK / ui-demo pattern: hold a [RequestLocationUpdates] lease while the antenna
     * is on, poll [GetCurrentLocation] only until we get a fresh fix (not a pre-lease cache),
     * then stop polling. Falls back to [GetDefaultLocation] if GPS never arrives.
     */
    private fun startLocationSession() {
        stopLocationSession(clearState = false)
        _state.update { it.copy(locationOn = true, locating = true, myLocation = null, nearest = null) }
        val sessionStartMs = System.currentTimeMillis()
        locationLeaseJob = viewModelScope.launch {
            while (isActive) {
                callRemoteServiceMethod(LightServiceMethod.RequestLocationUpdates, Unit)
                delay(20.seconds)
            }
        }
        locateJob = viewModelScope.launch {
            val index = awaitIndex()
            // Immediate attempt, then every 2s (same cadence as ui-demo) — few times only.
            var fix: LatLon? = null
            for (attempt in 0 until 5) {
                if (attempt > 0) delay(2.seconds)
                val r = callRemoteServiceMethod(LightServiceMethod.GetCurrentLocation, Unit).getOrNull()
                if (isFreshCurrentFix(r, sessionStartMs)) {
                    fix = LatLon(r!!.latitude!!, r.longitude!!)
                    break
                }
            }
            if (fix == null) {
                val fallback = callRemoteServiceMethod(LightServiceMethod.GetDefaultLocation, Unit).getOrNull()
                if (fallback?.latitude != null && fallback.longitude != null) {
                    fix = LatLon(fallback.latitude!!, fallback.longitude!!)
                }
            }
            if (!isActive) return@launch
            val nearest = fix?.let { index.nearest(it.lat, it.lon).firstOrNull() }
            _state.update {
                it.copy(
                    myLocation = fix,
                    nearest = nearest?.let { (station, meters) -> NearestStation(station.id, meters) },
                    locating = false,
                )
            }
        }
    }

    /**
     * ui-demo requires lat/lon plus accuracy and timestamp. We also reject fixes older than this
     * antenna session so a stale LightOS cache cannot win after toggling the antenna off and on.
     */
    private fun isFreshCurrentFix(
        r: LightServiceMethod.GetCurrentLocation.Response?,
        sessionStartMs: Long,
    ): Boolean {
        if (r?.latitude == null || r.longitude == null) return false
        if (r.accuracyMeters == null || r.timestampMs == null) return false
        // Allow a small clock skew; anything clearly from before this enable is stale.
        return r.timestampMs!! >= sessionStartMs - 5_000L
    }

    private suspend fun awaitIndex(): MetroIndex {
        while (true) {
            _state.value.index?.let { return it }
            delay(50)
        }
    }

    fun selectStation(id: String, reason: String = "", fromLineId: String? = null) {
        val saved = _state.value.saved
        val sameStation = _state.value.liveStationId == id
        _state.update {
            it.copy(
                stationId = id,
                stationReason = reason.ifEmpty { if (id in saved) "Saved" else "" },
                stationOriginLineId = fromLineId,
                mode = Mode.Station,
                liveState = if (sameStation) it.liveState else FetchState.Idle,
            )
        }
        viewModelScope.launch { prefs.setLastStation(id) }
        refreshLiveIfStale()
    }

    /**
     * Leave the station page. Returns a line id when the station was opened from that
     * line’s list so the UI can push [LineStationsScreen] again; otherwise null (Home).
     */
    fun backFromStation(): String? {
        val lineId = _state.value.stationOriginLineId
        _state.update {
            it.copy(mode = Mode.Home, stationOriginLineId = null)
        }
        return lineId
    }

    fun setAllLines(all: Boolean) {
        _state.update { it.copy(allLines = all) }
    }

    fun setMode(mode: Mode) {
        _state.update { it.copy(mode = mode) }
        if (mode == Mode.Station) refreshLiveIfStale()
    }

    fun toggleMapStyle() {
        val next = if (_state.value.mapStyle == MapStyle.Diagram) MapStyle.Geographic else MapStyle.Diagram
        _state.update { it.copy(mapStyle = next) }
        viewModelScope.launch { prefs.setMapStyle(next.name) }
    }

    fun toggleSaved() {
        val id = _state.value.stationId ?: return
        val next = _state.value.saved.let { if (id in it) it - id else it + id }
        _state.update { it.copy(saved = next) }
        viewModelScope.launch { prefs.setSaved(next) }
    }

    fun toggleFavoriteLine(lineId: String) {
        val next = _state.value.favoriteLines.let { if (lineId in it) it - lineId else it + lineId }
        _state.update { it.copy(favoriteLines = next) }
        viewModelScope.launch { prefs.setFavoriteLines(next) }
    }

    fun setMapShowAllLines(showAll: Boolean) {
        _state.update { it.copy(mapShowAllLines = showAll) }
        viewModelScope.launch { prefs.setMapShowAllLines(showAll) }
    }

    /** Line ids the map should draw; null means every line. */
    fun visibleMapLineIds(): Set<String>? {
        val fav = _state.value.favoriteLines
        if (fav.isEmpty() || _state.value.mapShowAllLines) return null
        return fav
    }

    fun refreshLive() {
        val index = _state.value.index ?: return
        val stationId = _state.value.stationId ?: return
        val station = index.station(stationId) ?: return
        if (liveJob?.isActive == true && _state.value.liveStationId == stationId) return
        liveJob?.cancel()
        liveJob = viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(liveState = FetchState.Loading) }
            val (routeIds, stopIds) = stationRouteAndStopIds(index, station)
            val result = fetchWithToken(station, routeIds, stopIds)
            // Ignore late response if the user already navigated to another station.
            if (_state.value.stationId != stationId) return@launch
            result.fold(
                onSuccess = { snap ->
                    _state.update {
                        it.copy(
                            liveStationId = stationId,
                            liveSnapshot = snap,
                            liveState = FetchState.Ok,
                            now = Instant.now(),
                        )
                    }
                },
                onFailure = {
                    _state.update { it.copy(liveState = FetchState.Failed, now = Instant.now()) }
                },
            )
        }
    }

    private fun refreshLiveIfStale() {
        val s = _state.value
        if (s.mode != Mode.Station || s.stationId == null || s.index == null) return
        val fresh = s.liveStationId == s.stationId &&
            s.liveSnapshot != null &&
            Duration.between(s.liveSnapshot.fetchedAt, Instant.now()) <= LIVE_STALE_AFTER
        if (!fresh) refreshLive()
    }

    private suspend fun fetchWithToken(
        station: io.github.darrenfishell.lametro.data.Station,
        routeIds: Set<String>,
        stopIds: Set<String>,
    ): Result<StationLiveSnapshot> {
        val token = ensureToken().getOrElse { return Result.failure(it) }
        val first = proxy.stationDepartures(token, station, routeIds, stopIds)
        val err = first.exceptionOrNull()
        if (err is ProxyAuthException && err.statusCode == 401) {
            // Token missing/expired on server (e.g. fresh local DB): re-register once.
            proxyToken = null
            prefs.clearProxyToken()
            val refreshed = ensureToken().getOrElse { return Result.failure(it) }
            return proxy.stationDepartures(refreshed, station, routeIds, stopIds)
        }
        return first
    }

    private suspend fun ensureToken(): Result<String> {
        proxyToken?.let { return Result.success(it) }
        prefs.read().proxyToken?.let {
            proxyToken = it
            return Result.success(it)
        }
        return proxy.register().map { reg ->
            proxyToken = reg.token
            prefs.setProxyToken(reg.installId, reg.token)
            reg.token
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopLocationSession(clearState = false)
        proxy.close()
    }
}
