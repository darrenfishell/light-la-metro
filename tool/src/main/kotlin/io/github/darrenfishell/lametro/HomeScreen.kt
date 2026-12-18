package io.github.darrenfishell.lametro

import android.Manifest
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.checkPermission
import com.thelightphone.sdk.rememberPermissionRequestLauncher
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.shared.asKotlinResult
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.LocalHapticsEnabled
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import io.github.darrenfishell.lametro.data.Line
import io.github.darrenfishell.lametro.data.MetroIndex
import io.github.darrenfishell.lametro.data.buildStationView
import io.github.darrenfishell.lametro.ui.AlertsContent
import io.github.darrenfishell.lametro.ui.LandingContent
import io.github.darrenfishell.lametro.ui.NearbyStation
import io.github.darrenfishell.lametro.ui.MetroMap
import io.github.darrenfishell.lametro.ui.StationContent
import io.github.darrenfishell.lametro.ui.rememberAntennaPainter
import io.github.darrenfishell.lametro.ui.rememberFitExtentsPainter

@InitialScreen
class HomeScreen(private val sealedActivity: SealedLightActivity) :
    LightScreen<Unit, HomeViewModel>(sealedActivity) {

    private var resumeCount by mutableIntStateOf(0)

    override val viewModelClass: Class<HomeViewModel>
        get() = HomeViewModel::class.java

    override fun createViewModel(): HomeViewModel =
        HomeViewModel(lightContext::readAsset, MetroPrefs(lightContext.dataStore))

    override fun willShow() {
        resumeCount++
        viewModel.reloadPrefs()
    }

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val state by viewModel.state.collectAsState()
        val permissionLauncher = rememberPermissionRequestLauncher(Manifest.permission.ACCESS_FINE_LOCATION)

        // Location is opt-in from the antenna, so this only reports the permission; it never prompts by itself.
        LaunchedEffect(resumeCount) {
            val granted = checkPermission(Manifest.permission.ACCESS_FINE_LOCATION).asKotlinResult
                .map { it.permissionResult == LightServiceMethod.GetPermission.Result.Granted }
                .getOrDefault(false)
            viewModel.onPermission(granted)
        }

        LightTheme(colors = themeColors) {
            Column(
                Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                when (state.mode) {
                    Mode.Home -> HomeMode(state, onAntenna = {
                        if (state.permissionGranted) {
                            viewModel.setLocationWanted(!state.locationOn)
                        } else {
                            viewModel.setLocationWanted(true)
                            permissionLauncher?.launch()
                        }
                    })
                    Mode.Station -> StationMode(state)
                    Mode.Map -> MapMode(state, onEnableLocation = {
                        viewModel.setLocationWanted(true)
                        if (!state.permissionGranted) permissionLauncher?.launch()
                    })
                    Mode.Alerts -> AlertsMode(state)
                }
                // LightBottomBar allows at most three text items; Station is opened from Home, not a fourth tab.
                LightBottomBar(
                    items = listOf(
                        LightBarButton.Text("HOME", enabled = state.mode != Mode.Home) { viewModel.setMode(Mode.Home) },
                        LightBarButton.Text("MAP", enabled = state.mode != Mode.Map) { viewModel.setMode(Mode.Map) },
                        LightBarButton.Text("ALERTS", enabled = state.mode != Mode.Alerts) { viewModel.setMode(Mode.Alerts) },
                    ),
                )
            }
        }
    }

    private fun openPicker(state: HomeUiState) {
        val index = state.index ?: return
        navigateTo({ StationPickerScreen(it, index, state.myLocation, state.saved) }) { id ->
            viewModel.selectStation(id)
        }
    }

    private fun openLine(index: MetroIndex, line: Line, state: HomeUiState) {
        navigateTo({
            LineStationsScreen(
                it,
                index,
                line,
                state.myLocation,
                favoriteLines = state.favoriteLines,
                onToggleFavorite = viewModel::toggleFavoriteLine,
            )
        }) { id -> viewModel.selectStation(id, fromLineId = line.id) }
    }

    @Composable
    private fun androidx.compose.foundation.layout.ColumnScope.HomeMode(state: HomeUiState, onAntenna: () -> Unit) {
        val index = state.index
        HomeTitleBar(locationOn = state.locationOn, onAntenna = onAntenna)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.loadError != null -> Centered(state.loadError)
                index == null -> Centered("Loading…")
                else -> LandingContent(
                    index = index,
                    locationOn = state.locationOn,
                    locating = state.locating,
                    nearby = state.nearest?.let { n -> index.station(n.stationId)?.let { NearbyStation(it, n.meters) } },
                    allLines = state.allLines,
                    lastViewed = state.stationId?.let { index.station(it) },
                    savedStations = state.saved.mapNotNull { index.station(it) }
                        .sortedBy { it.name },
                    onLine = { line -> openLine(index, line, state) },
                    onStation = { station ->
                        viewModel.selectStation(
                            station.id,
                            when {
                                station.id == state.nearest?.stationId -> "Nearest to you"
                                station.id in state.saved -> "Saved"
                                else -> ""
                            },
                        )
                    },
                    onMap = { viewModel.setMode(Mode.Map) },
                    onAllLines = viewModel::setAllLines,
                    favoriteLines = index.lines.filter { it.id in state.favoriteLines }.sortedBy { it.isBusway },
                )
            }
        }
    }

    @Composable
    private fun androidx.compose.foundation.layout.ColumnScope.StationMode(state: HomeUiState) {
        val index = state.index
        val station = state.stationId?.let { index?.station(it) }
        val saved = station != null && station.id in state.saved
        val fromLine = state.stationOriginLineId != null
        LightTopBar(
            leftButton = LightBarButton.LightIcon(
                LightIcons.BACK,
                onClick = {
                    val lineId = viewModel.backFromStation()
                    if (lineId != null && index != null) {
                        index.lines.find { it.id == lineId }?.let { openLine(index, it, state) }
                    }
                },
                contentDescription = if (fromLine) "Back to line" else "Back to home",
            ),
            center = LightTopBarCenter.TwoLineDetail(
                line1 = station?.name ?: "LA Metro",
                line2 = when {
                    station == null -> "Tap to choose a station"
                    state.stationReason.isNotEmpty() -> state.stationReason
                    else -> station.lines.joinToString(" · ") { "$it Line" }
                },
                onClick = { openPicker(state) },
            ),
            rightButton = station?.let {
                LightBarButton.LightIcon(
                    if (saved) LightIcons.STAR else LightIcons.STAR_OUTLINE,
                    onClick = viewModel::toggleSaved,
                    contentDescription = if (saved) "Remove saved station" else "Save station",
                )
            },
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.loadError != null -> Centered(state.loadError)
                index == null || station == null -> Centered("Tap the title to choose a station.")
                else -> {
                    val snapshot = state.liveSnapshot.takeIf { state.liveStationId == station.id }
                    val view = remember(station, snapshot, state.now) {
                        buildStationView(index, station, state.now, snapshot)
                    }
                    androidx.compose.runtime.key(station.id) {
                        StationContent(
                            view = view,
                            now = state.now,
                            liveState = state.liveState,
                            liveAt = snapshot?.fetchedAt,
                            onRefresh = viewModel::refreshLive,
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun androidx.compose.foundation.layout.ColumnScope.MapMode(
        state: HomeUiState,
        onEnableLocation: () -> Unit,
    ) {
        var centerOnMe by rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
        var fitAll by rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
        var pendingCenterOnMe by rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
        val hasFavorites = state.favoriteLines.isNotEmpty()
        val showingFavorites = hasFavorites && !state.mapShowAllLines
        val geographic = state.mapStyle == MapStyle.Geographic
        val hasLocation = state.myLocation != null
        // Crosshair with no fix yet: turn location on, then center once a fix arrives.
        LaunchedEffect(hasLocation, state.myLocation) {
            if (pendingCenterOnMe && hasLocation) {
                pendingCenterOnMe = false
                centerOnMe++
            }
        }
        MapTitleBar(
            title = buildString {
                append(if (geographic) "Geographic" else "Diagram")
                if (hasFavorites) {
                    append(" | ")
                    append(if (showingFavorites) "Favorites" else "All lines")
                }
            },
            onStationList = { openPicker(state) },
        )
        Row(Modifier.weight(1f).fillMaxWidth()) {
            MapIconRail(
                geographic = geographic,
                hasFavorites = hasFavorites,
                showingFavorites = showingFavorites,
                hasLocation = hasLocation,
                locating = state.locating,
                onToggleStyle = viewModel::toggleMapStyle,
                onToggleFavorites = { viewModel.setMapShowAllLines(showingFavorites) },
                onCenterOnMe = {
                    if (hasLocation) {
                        centerOnMe++
                    } else {
                        pendingCenterOnMe = true
                        onEnableLocation()
                    }
                },
                onFitAll = { fitAll++ },
            )
            Box(Modifier.weight(1f).fillMaxSize()) {
                val index = state.index
                if (index == null) {
                    Centered("Loading map…")
                } else {
                    val hapticsEnabled = LocalHapticsEnabled.current
                    MetroMap(
                        index = index,
                        style = state.mapStyle,
                        selectedId = state.stationId,
                        myLocation = state.myLocation,
                        centerOnMeSignal = centerOnMe,
                        fitAllSignal = fitAll,
                        onStationTap = {
                            if (hapticsEnabled) sealedActivity.vibrator.click()
                            viewModel.selectStation(it, "From the map")
                        },
                        visibleLineIds = viewModel.visibleMapLineIds(),
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }

    @Composable
    private fun androidx.compose.foundation.layout.ColumnScope.AlertsMode(state: HomeUiState) {
        LightTopBar(
            center = LightTopBarCenter.Text("Service"),
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val index = state.index
            if (index == null) {
                Centered("Loading…")
            } else {
                AlertsContent(
                    index = index,
                    now = state.now,
                    onAbout = { navigateTo(::AboutScreen) },
                )
            }
        }
    }
}

@Composable
private fun HomeTitleBar(locationOn: Boolean, onAntenna: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(3f.gridUnitsAsDp())
            .padding(horizontal = 1f.gridUnitsAsDp()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        LightText("LA Metro", LightTextVariant.Fine)
        Image(
            painter = rememberAntennaPainter(locationOn),
            contentDescription = if (locationOn) "Location on" else "Location off",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .padding(start = 10.dp)
                .size(2f.gridUnitsAsDp())
                .lightClickable(
                    onClickLabel = if (locationOn) "Turn location off" else "Turn location on",
                    onClick = onAntenna,
                )
                .padding(6.dp),
        )
    }
}

@Composable
private fun MapTitleBar(
    title: String,
    onStationList: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(3f.gridUnitsAsDp())
            .padding(horizontal = 1f.gridUnitsAsDp()),
    ) {
        LightIcon(
            LightIcons.LIST,
            size = 1.8f,
            contentDescription = "Station list",
            modifier = Modifier
                .align(Alignment.CenterStart)
                .lightClickable(onClickLabel = "Station list", onClick = onStationList)
                .padding(8.dp),
        )
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            LightText(title, LightTextVariant.Fine)
        }
    }
}

@Composable
private fun MapIconRail(
    geographic: Boolean,
    hasFavorites: Boolean,
    showingFavorites: Boolean,
    hasLocation: Boolean,
    locating: Boolean,
    onToggleStyle: () -> Unit,
    onToggleFavorites: () -> Unit,
    onCenterOnMe: () -> Unit,
    onFitAll: () -> Unit,
) {
    // Same hit target + size chain as LightIcon (clickable → padding → size), centered in the rail.
    fun railModifier(
        enabled: Boolean = true,
        onClickLabel: String,
        onClick: () -> Unit,
    ) = Modifier
        .lightClickable(enabled = enabled, onClickLabel = onClickLabel, onClick = onClick)
        .padding(8.dp)

    Column(
        Modifier
            .fillMaxHeight()
            .padding(start = 1f.gridUnitsAsDp())
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceEvenly,
    ) {
        // Style icon shows the target view.
        LightIcon(
            if (geographic) LightIcons.DIRECTIONS_SUBWAY else LightIcons.MAP,
            size = 1.8f,
            contentDescription = if (geographic) "Switch to diagram" else "Switch to geographic",
            modifier = railModifier(
                onClickLabel = if (geographic) "Switch to diagram" else "Switch to geographic",
                onClick = onToggleStyle,
            ),
        )
        if (hasFavorites) {
            // Star shows current filter: filled = favorites, outline = all lines.
            LightIcon(
                if (showingFavorites) LightIcons.STAR else LightIcons.STAR_OUTLINE,
                size = 1.8f,
                contentDescription = if (showingFavorites) "Favorites, tap for all lines" else "All lines, tap for favorites",
                modifier = railModifier(
                    onClickLabel = if (showingFavorites) "Show all lines" else "Show favorite lines",
                    onClick = onToggleFavorites,
                ),
            )
        }
        // Crosshair: center on user (zooms in if at fit). Without a fix, enables location first.
        LightIcon(
            LightIcons.CROSSHAIR,
            size = 1.8f,
            contentDescription = when {
                hasLocation -> "Center on my location"
                locating -> "Finding location…"
                else -> "Center on my location (enable location)"
            },
            modifier = railModifier(
                enabled = !locating || hasLocation,
                onClickLabel = "Center on my location",
                onClick = onCenterOnMe,
            ),
        )
        // Fit extents: same LightIcon size/tint treatment so it shares the rail axis.
        val fitLabel = if (showingFavorites) "Show all favorite lines" else "Show entire network"
        Icon(
            painter = rememberFitExtentsPainter(),
            contentDescription = fitLabel,
            tint = LightThemeTokens.colors.content,
            modifier = railModifier(onClickLabel = fitLabel, onClick = onFitAll)
                .size(1.8f.gridUnitsAsDp()),
        )
    }
}

@Composable
private fun Centered(text: String) {
    Box(Modifier.fillMaxSize().padding(2f.gridUnitsAsDp()), contentAlignment = Alignment.Center) {
        LightText(text, LightTextVariant.Detail, lighten = true)
    }
}
