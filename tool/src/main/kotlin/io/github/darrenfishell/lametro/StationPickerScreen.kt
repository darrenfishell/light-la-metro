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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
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
import io.github.darrenfishell.lametro.data.formatDistance
import io.github.darrenfishell.lametro.data.lineLayout
import io.github.darrenfishell.lametro.ui.CompassCaption
import io.github.darrenfishell.lametro.ui.LineBullet
import io.github.darrenfishell.lametro.ui.LineBullets
import io.github.darrenfishell.lametro.ui.SectionHeader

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
) : SimpleLightScreen<String>(sealedActivity) {

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        val layout = remember { index.lineLayout(line.id) }
        // Only a station on this line is worth flagging as the place to start.
        val nearest = remember {
            myLocation?.let { index.nearest(it.lat, it.lon, count = 1).firstOrNull() }
                ?.takeIf { (station, _) -> line.id in station.lines }
        }
        LightTheme(colors = themeColors) {
            Column(Modifier.fillMaxSize().background(LightThemeTokens.colors.background)) {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(LightIcons.BACK, onClick = { goBack() }),
                    center = LightTopBarCenter.Text(line.name),
                )
                LightScrollView(Modifier.weight(1f).padding(horizontal = 1f.gridUnitsAsDp())) {
                    val stations = layout.stations
                    val row: @Composable (Station) -> Unit = { station ->
                        val detail = nearest?.takeIf { it.first.id == station.id }?.let { "Nearest · " + formatDistance(it.second) }
                        StationRow(station, detail, transfersOnly = line.id) { goBack(station.id) }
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

@Composable
private fun StationRow(station: Station, detail: String? = null, transfersOnly: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().lightClickable(onClick = onClick).padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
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
        Modifier.fillMaxWidth().lightClickable(onClick = onClick).padding(vertical = 7.dp),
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
