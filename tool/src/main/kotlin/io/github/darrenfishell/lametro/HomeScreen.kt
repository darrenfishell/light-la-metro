package io.github.darrenfishell.lametro

import android.Manifest
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.checkPermission
import com.thelightphone.sdk.rememberPermissionRequestLauncher
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.shared.asKotlinResult
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import io.github.darrenfishell.lametro.data.buildStationView
import io.github.darrenfishell.lametro.ui.AlertsContent
import io.github.darrenfishell.lametro.ui.LandingContent
import io.github.darrenfishell.lametro.ui.NearbyStation
import io.github.darrenfishell.lametro.ui.rememberAntennaPainter
import io.github.darrenfishell.lametro.ui.MetroMap
import io.github.darrenfishell.lametro.ui.StationContent

@InitialScreen
class HomeScreen(sealedActivity: SealedLightActivity) :
    LightScreen<Unit, HomeViewModel>(sealedActivity) {

    private var resumeCount by mutableIntStateOf(0)

    override val viewModelClass: Class<HomeViewModel>
        get() = HomeViewModel::class.java

    override fun createViewModel(): HomeViewModel =
        HomeViewModel(lightContext::readAsset, MetroPrefs(lightContext.dataStore))

    override fun willShow() {
        resumeCount++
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
                    Mode.Map -> MapMode(state)
                    Mode.Alerts -> AlertsMode(state)
                }
                LightBottomBar(
                    items = buildList {
                        add(LightBarButton.Text("HOME", enabled = state.mode != Mode.Home) { viewModel.setMode(Mode.Home) })
                        if (state.stationId != null) {
                            add(LightBarButton.Text("STATION", enabled = state.mode != Mode.Station) { viewModel.setMode(Mode.Station) })
                        }
                        add(LightBarButton.Text("MAP", enabled = state.mode != Mode.Map) { viewModel.setMode(Mode.Map) })
                        add(LightBarButton.Text("ALERTS", enabled = state.mode != Mode.Alerts) { viewModel.setMode(Mode.Alerts) })
                    },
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

    @Composable
    private fun androidx.compose.foundation.layout.ColumnScope.HomeMode(state: HomeUiState, onAntenna: () -> Unit) {
        val index = state.index
        LightTopBar(
            leftButton = LightBarButton.Icon(
                painter = rememberAntennaPainter(state.locationOn),
                onClick = onAntenna,
                contentDescription = if (state.locationOn) "Location on" else "Location off",
            ),
            center = LightTopBarCenter.Text("LA Metro"),
        )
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
                    onLine = { line ->
                        navigateTo({ LineStationsScreen(it, index, line, state.myLocation) }) { id -> viewModel.selectStation(id) }
                    },
                    onStation = { station ->
                        viewModel.selectStation(station.id, if (station.id == state.nearest?.stationId) "Nearest to you" else "")
                    },
                    onMap = { viewModel.setMode(Mode.Map) },
                    onAllLines = viewModel::setAllLines,
                )
            }
        }
    }

    @Composable
    private fun androidx.compose.foundation.layout.ColumnScope.StationMode(state: HomeUiState) {
        val index = state.index
        val station = state.stationId?.let { index?.station(it) }
        val saved = station != null && station.id in state.saved
        LightTopBar(
            leftButton = station?.let {
                LightBarButton.LightIcon(if (saved) LightIcons.STAR else LightIcons.STAR_OUTLINE, onClick = viewModel::toggleSaved)
            },
            center = LightTopBarCenter.TwoLineDetail(
                line1 = station?.name ?: "LA Metro",
                line2 = when {
                    station == null -> "Tap to choose a station"
                    state.stationReason.isNotEmpty() -> state.stationReason
                    else -> station.lines.joinToString(" · ") { "$it Line" }
                },
                onClick = { openPicker(state) },
            ),
            rightButton = station?.let { LightBarButton.LightIcon(LightIcons.REFRESH, onClick = viewModel::refreshLive) },
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.loadError != null -> Centered(state.loadError)
                index == null || station == null -> Centered("Tap the title to choose a station.")
                else -> {
                    val view = remember(station, state.snapshot, state.now) {
                        buildStationView(index, station, state.snapshot, state.now)
                    }
                    androidx.compose.runtime.key(station.id) {
                        StationContent(view, state.now, state.liveState, state.snapshot?.fetchedAt)
                    }
                }
            }
        }
    }

    @Composable
    private fun androidx.compose.foundation.layout.ColumnScope.MapMode(state: HomeUiState) {
        var recenter by rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
        LightTopBar(
            leftButton = LightBarButton.LightIcon(LightIcons.LIST, onClick = { openPicker(state) }),
            center = LightTopBarCenter.TwoLineDetail(
                line1 = if (state.mapStyle == MapStyle.Diagram) "Diagram" else "Geographic",
                line2 = "Tap to switch view",
                onClick = viewModel::toggleMapStyle,
            ),
            rightButton = LightBarButton.LightIcon(LightIcons.CROSSHAIR, onClick = { recenter++ }),
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val index = state.index
            if (index == null) {
                Centered("Loading map…")
            } else {
                MetroMap(
                    index = index,
                    style = state.mapStyle,
                    selectedId = state.stationId,
                    myLocation = state.myLocation,
                    recenterSignal = recenter,
                    onStationTap = { viewModel.selectStation(it, "From the map") },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    @Composable
    private fun androidx.compose.foundation.layout.ColumnScope.AlertsMode(state: HomeUiState) {
        LightTopBar(
            center = LightTopBarCenter.Text("Service"),
            rightButton = LightBarButton.LightIcon(LightIcons.REFRESH, onClick = viewModel::refreshService),
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val index = state.index
            if (index == null) {
                Centered("Loading…")
            } else {
                AlertsContent(
                    index = index,
                    snapshot = state.snapshot,
                    liveState = state.liveState,
                    summary = state.canceled,
                    now = state.now,
                    onAbout = { navigateTo(::AboutScreen) },
                )
            }
        }
    }
}

@Composable
private fun Centered(text: String) {
    Box(Modifier.fillMaxSize().padding(2f.gridUnitsAsDp()), contentAlignment = Alignment.Center) {
        LightText(text, LightTextVariant.Detail, lighten = true)
    }
}
