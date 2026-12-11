package io.github.darrenfishell.lametro

import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.callRemoteServiceMethod
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.shared.getOrNull
import io.github.darrenfishell.lametro.data.MetroIndex
import io.github.darrenfishell.lametro.data.formatDistance
import io.github.darrenfishell.lametro.live.CanceledSummary
import io.github.darrenfishell.lametro.live.MetroLive
import io.github.darrenfishell.lametro.live.TripSnapshot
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
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

enum class Mode { Station, Map, Alerts }

enum class MapStyle { Diagram, Geographic }

enum class FetchState { Idle, Loading, Ok, Failed }

data class LatLon(val lat: Double, val lon: Double)

data class HomeUiState(
    val index: MetroIndex? = null,
    val loadError: String? = null,
    val mode: Mode = Mode.Station,
    val stationId: String? = null,
    val stationReason: String = "",
    val locating: Boolean = true,
    val saved: Set<String> = emptySet(),
    val snapshot: TripSnapshot? = null,
    val liveState: FetchState = FetchState.Idle,
    val mapStyle: MapStyle = MapStyle.Diagram,
    val myLocation: LatLon? = null,
    val canceled: CanceledSummary? = null,
    val canceledState: FetchState = FetchState.Idle,
    val now: Instant = Instant.now(),
)

private val LIVE_STALE_AFTER: Duration = Duration.ofMinutes(2)
private const val FALLBACK_STATION_NAME = "Union"

class HomeViewModel(
    private val readAsset: (String) -> ByteArray,
    private val prefs: MetroPrefs,
) : LightViewModel<Unit>() {
    private val live = MetroLive()
    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    private var userPickedStation = false
    private var located = false
    private var tickJob: Job? = null
    private var liveJob: Job? = null

    init {
        viewModelScope.launch {
            val index = runCatching { MetroStore.index(readAsset) }.getOrElse {
                _state.update { s -> s.copy(loadError = "Could not load Metro data.") }
                return@launch
            }
            val saved = prefs.read()
            _state.update {
                it.copy(
                    index = index,
                    saved = saved.saved,
                    mapStyle = if (saved.mapStyle == MapStyle.Geographic.name) MapStyle.Geographic else MapStyle.Diagram,
                    stationId = it.stationId ?: saved.lastStation?.takeIf { id -> index.station(id) != null },
                    stationReason = if (saved.lastStation != null) "Last viewed" else it.stationReason,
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

    /** Picks a starting station once: device location, then the dashboard default, then the last one viewed. */
    fun locate(hasPermission: Boolean) {
        if (located) return
        located = true
        viewModelScope.launch {
            val index = awaitIndex()
            val fix = if (hasPermission) currentFix() else null
            val fallback = fix ?: defaultLocation()
            _state.update { it.copy(myLocation = fix) }
            if (!userPickedStation) {
                if (fallback != null) {
                    val (nearest, meters) = index.nearest(fallback.lat, fallback.lon).first()
                    val reason = if (fix != null) "Nearest · ${formatDistance(meters)}" else "Near your default location"
                    selectStation(nearest.id, reason, userChoice = false)
                } else if (_state.value.stationId == null) {
                    val union = index.stations.first { it.name == FALLBACK_STATION_NAME }
                    selectStation(union.id, "Set your location to find the nearest station", userChoice = false)
                }
            }
            _state.update { it.copy(locating = false) }
            refreshLiveIfStale()
        }
    }

    private suspend fun currentFix(): LatLon? {
        val lease = viewModelScope.launch {
            while (isActive) {
                callRemoteServiceMethod(LightServiceMethod.RequestLocationUpdates, Unit)
                delay(25.seconds)
            }
        }
        try {
            repeat(8) {
                val r = callRemoteServiceMethod(LightServiceMethod.GetCurrentLocation, Unit).getOrNull()
                if (r?.latitude != null && r.longitude != null) return LatLon(r.latitude!!, r.longitude!!)
                delay(750)
            }
            return null
        } finally {
            lease.cancel()
            withContext(NonCancellable) {
                callRemoteServiceMethod(LightServiceMethod.ReleaseLocationUpdates, Unit)
            }
        }
    }

    private suspend fun defaultLocation(): LatLon? {
        val r = callRemoteServiceMethod(LightServiceMethod.GetDefaultLocation, Unit).getOrNull() ?: return null
        val lat = r.latitude ?: return null
        val lon = r.longitude ?: return null
        return LatLon(lat, lon)
    }

    private suspend fun awaitIndex(): MetroIndex {
        while (true) {
            _state.value.index?.let { return it }
            delay(50)
        }
    }

    fun selectStation(id: String, reason: String = "", userChoice: Boolean = true) {
        if (userChoice) userPickedStation = true
        val saved = _state.value.saved
        _state.update {
            it.copy(
                stationId = id,
                stationReason = reason.ifEmpty { if (id in saved) "Saved" else "" },
                mode = Mode.Station,
            )
        }
        viewModelScope.launch { prefs.setLastStation(id) }
        refreshLiveIfStale()
    }

    fun setMode(mode: Mode) {
        _state.update { it.copy(mode = mode) }
        if (mode == Mode.Alerts) {
            refreshLiveIfStale(requireStation = false)
            if (_state.value.canceledState != FetchState.Loading) refreshAlerts()
        }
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

    fun refreshLive() {
        if (liveJob?.isActive == true) return
        liveJob = viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(liveState = FetchState.Loading) }
            live.railTripUpdates().fold(
                onSuccess = { snap -> _state.update { it.copy(snapshot = snap, liveState = FetchState.Ok, now = Instant.now()) } },
                onFailure = { _state.update { it.copy(liveState = FetchState.Failed, now = Instant.now()) } },
            )
        }
    }

    fun refreshService() {
        refreshLive()
        refreshAlerts()
    }

    private fun refreshLiveIfStale(requireStation: Boolean = true) {
        val snap = _state.value.snapshot
        if (requireStation && _state.value.stationId == null) return
        if (snap == null || Duration.between(snap.fetchedAt, Instant.now()) > LIVE_STALE_AFTER) refreshLive()
    }

    fun refreshAlerts() {
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(canceledState = FetchState.Loading) }
            live.canceledSummary().fold(
                onSuccess = { summary -> _state.update { it.copy(canceled = summary, canceledState = FetchState.Ok) } },
                onFailure = { _state.update { it.copy(canceledState = FetchState.Failed) } },
            )
        }
    }

    override fun onCleared() {
        super.onCleared()
        live.close()
    }
}
