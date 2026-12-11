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
                            navigateTo({ LineStationsScreen(it, index, line) }) { id -> goBack(id) }
                        }
                    }
                    Spacer(Modifier.height(1f.gridUnitsAsDp()))
                }
            }
        }
    }
}

class LineStationsScreen(
    sealedActivity: SealedLightActivity,
    private val index: MetroIndex,
    private val line: Line,
) : SimpleLightScreen<String>(sealedActivity) {

    @Composable
    override fun Content() {
        val themeColors by LightThemeController.colors.collectAsState()
        LightTheme(colors = themeColors) {
            Column(Modifier.fillMaxSize().background(LightThemeTokens.colors.background)) {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(LightIcons.BACK, onClick = { goBack() }),
                    center = LightTopBarCenter.Text(line.name),
                )
                LightScrollView(Modifier.weight(1f).padding(horizontal = 1f.gridUnitsAsDp())) {
                    index.stationsOnLine(line.id).forEach { station ->
                        StationRow(station, transfersOnly = line.id) { goBack(station.id) }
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
