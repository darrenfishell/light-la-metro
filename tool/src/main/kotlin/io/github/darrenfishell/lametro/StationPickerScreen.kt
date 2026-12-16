package io.github.darrenfishell.lametro

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.rememberKeyboardOptions
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextInputEditor
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import io.github.darrenfishell.lametro.data.Line
import io.github.darrenfishell.lametro.data.MetroIndex
import io.github.darrenfishell.lametro.data.Station
import io.github.darrenfishell.lametro.data.distanceMeters
import io.github.darrenfishell.lametro.data.formatDistance
import io.github.darrenfishell.lametro.data.lineLayout
import io.github.darrenfishell.lametro.data.matchStationsWildcard
import io.github.darrenfishell.lametro.ui.CompassCaption
import io.github.darrenfishell.lametro.ui.LineBullet
import io.github.darrenfishell.lametro.ui.LineBullets
import io.github.darrenfishell.lametro.ui.SectionHeader
import kotlinx.coroutines.launch

/** Returns the chosen station id. */
class StationPickerScreen(
    sealedActivity: SealedLightActivity,
    private val index: MetroIndex,
    private val myLocation: LatLon?,
    private val saved: Set<String>,
) : SimpleLightScreen<String>(sealedActivity) {

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        LightTheme(colors = themeColors) {
            Column(Modifier.fillMaxSize().background(LightThemeTokens.colors.background)) {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(LightIcons.BACK, onClick = { goBack() }),
                    center = LightTopBarCenter.Text("Stations"),
                )
                LightScrollView(Modifier.weight(1f).padding(horizontal = 1f.gridUnitsAsDp())) {
                    if (myLocation != null) {
                        SectionHeader("Nearby")
                        index.nearest(myLocation.lat, myLocation.lon, count = 5).forEach { (station, meters) ->
                            StationRow(station, formatDistance(meters)) { goBack(station.id) }
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                    val savedStations = saved.mapNotNull { index.station(it) }.sortedBy { it.name }
                    if (savedStations.isNotEmpty()) {
                        SectionHeader("Saved")
                        savedStations.forEach { StationRow(it) { goBack(it.id) } }
                        Spacer(Modifier.height(10.dp))
                    }
                    SectionHeader("Lines")
                    index.lines.forEach { line ->
                        LineRow(index, line) {
                            navigateTo({ LineStationsScreen(it, index, line, myLocation) }) { id -> goBack(id) }
                        }
                    }
                    Spacer(Modifier.height(1f.gridUnitsAsDp()))
                }
            }
        }
    }
}

/** One line's stations top to bottom, with compass captions that follow the line as it changes axis. */
class LineStationsScreen(
    sealedActivity: SealedLightActivity,
    private val index: MetroIndex,
    private val line: Line,
    private val myLocation: LatLon? = null,
    private val favoriteLines: Set<String> = emptySet(),
    private val onToggleFavorite: ((String) -> Unit)? = null,
) : SimpleLightScreen<String>(sealedActivity) {

    // Kept on the screen instance so editText's result still applies after the editor
    // replaces this screen in composition (rememberSaveable would reset on the way back).
    private var flipped by mutableStateOf(false)
    private var queryText by mutableStateOf("")
    private var fromStationId by mutableStateOf<String?>(null)

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val prefs = remember { MetroPrefs(lightContext.dataStore) }
        val scope = rememberCoroutineScope()
        val base = remember { index.lineLayout(line.id) }
        var favorite by remember { mutableStateOf(line.id in favoriteLines) }
        LaunchedEffect(line.id) {
            favorite = if (onToggleFavorite != null) {
                line.id in favoriteLines
            } else {
                line.id in prefs.read().favoriteLines
            }
        }
        val layout = remember(base, flipped, fromStationId) {
            val oriented = if (flipped) base.flipped() else base
            oriented.startingAt(fromStationId)
        }
        val searchValue = fromStationId?.let { id -> base.stations.find { it.id == id }?.name } ?: queryText
        // Nearest stop on this line, not the global nearest (which may be on another line).
        val nearest = remember(myLocation, line.id) {
            myLocation?.let { loc ->
                index.stationsOnLine(line.id)
                    .map { it to distanceMeters(loc.lat, loc.lon, it.lat, it.lon) }
                    .minByOrNull { it.second }
            }
        }
        LightTheme(colors = themeColors) {
            Column(Modifier.fillMaxSize().background(LightThemeTokens.colors.background)) {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(LightIcons.BACK, onClick = { goBack() }),
                    center = LightTopBarCenter.Text(line.name),
                    rightButton = LightBarButton.LightIcon(
                        if (favorite) LightIcons.STAR else LightIcons.STAR_OUTLINE,
                        onClick = {
                            favorite = !favorite
                            val callback = onToggleFavorite
                            if (callback != null) {
                                callback(line.id)
                            } else {
                                scope.launch {
                                    val current = prefs.read().favoriteLines
                                    prefs.setFavoriteLines(
                                        if (line.id in current) current - line.id else current + line.id,
                                    )
                                }
                            }
                        },
                        contentDescription = if (favorite) "Remove favorite line" else "Favorite line",
                    ),
                )
                LightScrollView(Modifier.weight(1f).padding(horizontal = 1f.gridUnitsAsDp())) {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LightText(
                            "Search",
                            LightTextVariant.Superfine,
                            lighten = true,
                            modifier = Modifier.lightClickable(onClickLabel = "Search stations") {
                                navigateTo({
                                    LineStationSearchScreen(it, base.stations, line.name)
                                }) { id ->
                                    val station = base.stations.find { it.id == id }
                                    queryText = station?.name.orEmpty()
                                    fromStationId = id
                                }
                            },
                        )
                        LightText(
                            "Flip direction",
                            LightTextVariant.Superfine,
                            lighten = true,
                            modifier = Modifier.lightClickable(onClickLabel = "Flip direction") {
                                flipped = !flipped
                            },
                        )
                    }
                    if (fromStationId != null) {
                        LightText(
                            "From $searchValue · Clear",
                            LightTextVariant.Superfine,
                            lighten = true,
                            modifier = Modifier
                                .padding(bottom = 6.dp)
                                .lightClickable(onClickLabel = "Clear station search") {
                                    queryText = ""
                                    fromStationId = null
                                },
                        )
                    }
                    val stations = layout.stations
                    val row: @Composable (Station) -> Unit = { station ->
                        val near = nearest?.takeIf { it.first.id == station.id }
                        StationRow(
                            station = station,
                            detail = near?.let { "Nearest · " + formatDistance(it.second) },
                            transfersOnly = line.id,
                            nearest = near != null,
                        ) { goBack(station.id) }
                    }
                    var from = 0
                    layout.sections.forEachIndexed { i, section ->
                        val pivot = layout.pivotIndex(i)
                        CompassCaption(section.top, towardTop = true, place = stations[if (i == 0) 0 else from - 1].name)
                        for (n in from until (pivot ?: stations.size)) row(stations[n])
                        CompassCaption(section.bottom, towardTop = false, place = stations[pivot ?: stations.lastIndex].name)
                        if (pivot != null) {
                            // The station where the line turns belongs to both stretches, so it sits between their captions.
                            row(stations[pivot])
                            from = pivot + 1
                        }
                    }
                    Spacer(Modifier.height(1f.gridUnitsAsDp()))
                }
            }
        }
    }
}

/**
 * Station search for one line — same shape as Light contacts search: open the keyboard,
 * type (wildcard tokens: substring or `*`/`?`), then SEARCH. One match selects immediately;
 * otherwise show the filtered list to pick from.
 */
class LineStationSearchScreen(
    sealedActivity: SealedLightActivity,
    private val stations: List<Station>,
    private val lineName: String,
) : SimpleLightScreen<String>(sealedActivity) {

    private var picking by mutableStateOf(false)
    private var matches by mutableStateOf(stations)

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        if (picking) {
            LightTheme(colors = themeColors) {
                Column(Modifier.fillMaxSize().background(LightThemeTokens.colors.background)) {
                    LightTopBar(
                        leftButton = LightBarButton.LightIcon(LightIcons.BACK, onClick = { picking = false }),
                        center = LightTopBarCenter.Text("Find on $lineName"),
                    )
                    LightScrollView(Modifier.weight(1f).padding(horizontal = 1f.gridUnitsAsDp())) {
                        if (matches.isEmpty()) {
                            LightText(
                                "No stations matched",
                                LightTextVariant.Superfine,
                                lighten = true,
                                modifier = Modifier.padding(vertical = 8.dp),
                            )
                        }
                        matches.forEach { station ->
                            StationRow(station) { goBack(station.id) }
                        }
                        Spacer(Modifier.height(1f.gridUnitsAsDp()))
                    }
                }
            }
            return
        }

        val textState = rememberTextFieldState("")
        val keyboardOptionsFlow = rememberKeyboardOptions()
        LaunchedEffect(textState) {
            snapshotFlow { textState.text.toString() }.collect { q ->
                matches = matchStationsWildcard(q, stations)
            }
        }
        LightTheme(colors = themeColors) {
            LightTextInputEditor(
                title = "Find on $lineName",
                state = textState,
                onSubmit = {
                    matches = matchStationsWildcard(it.toString(), stations)
                    when {
                        matches.size == 1 -> goBack(matches.first().id)
                        else -> picking = true
                    }
                },
                onBack = { goBack() },
                keyboardOptionsFlow = keyboardOptionsFlow,
                modifier = Modifier.background(LightThemeTokens.colors.background),
                submitLabel = "SEARCH",
                singleLine = true,
                autoCapitalize = false,
            )
        }
    }
}

@Composable
private fun StationRow(
    station: Station,
    detail: String? = null,
    transfersOnly: String? = null,
    nearest: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().lightClickable(onClickLabel = station.name, onClick = onClick).padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (nearest) {
            LightIcon(LightIcons.CROSSHAIR, size = 1.4f, contentDescription = "Nearest station")
        }
        Column(Modifier.weight(1f)) {
            LightText(station.name, LightTextVariant.Detail, maxLines = 1, overflow = TextOverflow.Ellipsis)
            detail?.let { LightText(it, LightTextVariant.Superfine, lighten = true) }
        }
        val bullets = if (transfersOnly != null) station.lines - transfersOnly else station.lines
        LineBullets(bullets, size = 18.dp)
    }
}

@Composable
private fun LineRow(index: MetroIndex, line: Line, onClick: () -> Unit) {
    val ends = line.directions.map { index.stationName(it.terminus) }.distinct()
    Row(
        Modifier.fillMaxWidth().lightClickable(onClickLabel = line.name, onClick = onClick).padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LineBullet(line.id, size = 24.dp)
        Column(Modifier.weight(1f)) {
            LightText(line.name + if (line.isBusway) " · busway" else "", LightTextVariant.Detail)
            LightText(ends.joinToString(" – "), LightTextVariant.Superfine, lighten = true, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
