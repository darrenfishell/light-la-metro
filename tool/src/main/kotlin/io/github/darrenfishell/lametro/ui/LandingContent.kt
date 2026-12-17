package io.github.darrenfishell.lametro.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.thelightphone.sdk.ui.LightIcon
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import io.github.darrenfishell.lametro.data.Line
import io.github.darrenfishell.lametro.data.MetroIndex
import io.github.darrenfishell.lametro.data.Station
import io.github.darrenfishell.lametro.data.formatDistance

/** What the landing page needs to know about where the user is. */
data class NearbyStation(val station: Station, val meters: Double)

/**
 * The landing page: favorite lines first on the left, then other lines (near-me or all), and a map
 * button on the right with saved stations underneath. Location is toggled from the home title bar antenna.
 */
@Composable
fun LandingContent(
    index: MetroIndex,
    locationOn: Boolean,
    locating: Boolean,
    nearby: NearbyStation?,
    allLines: Boolean,
    lastViewed: Station?,
    savedStations: List<Station> = emptyList(),
    onLine: (Line) -> Unit,
    onStation: (Station) -> Unit,
    onMap: () -> Unit,
    onAllLines: (Boolean) -> Unit,
    favoriteLines: List<Line> = emptyList(),
) {
    val narrowed = nearby != null && !allLines
    val favoriteIds = favoriteLines.map { it.id }.toSet()
    val contextLines = (if (narrowed) index.lines.filter { it.id in nearby!!.station.lines } else index.lines)
        .sortedBy { it.isBusway }
    // Favorites always lead; below the rule are non-favorites for near-me or the full network.
    val otherLines = contextLines.filter { it.id !in favoriteIds }
    // Don't repeat nearest / last-viewed under Saved.
    val highlightedIds = setOfNotNull(nearby?.station?.id, lastViewed?.id)
    val savedBelowMap = savedStations.filter { it.id !in highlightedIds }

    Row(Modifier.fillMaxSize().padding(horizontal = 1f.gridUnitsAsDp())) {
        LineColumn(
            favoriteLines = favoriteLines,
            otherLines = otherLines,
            onLine = onLine,
            lineFilterLabel = when {
                nearby == null -> null
                narrowed -> "ALL LINES"
                else -> "NEAR ME"
            },
            onLineFilter = { onAllLines(narrowed) },
            modifier = Modifier.fillMaxHeight().width(3.5f.gridUnitsAsDp()),
        )
        LightScrollView(Modifier.weight(1f).padding(start = 1f.gridUnitsAsDp())) {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
                Suggestion(locationOn, locating, nearby, onStation)
                lastViewed?.takeIf { it.id != nearby?.station?.id }?.let { LastViewed(it, onStation) }
                MapButton(onMap)
                if (savedBelowMap.isNotEmpty()) {
                    SavedStations(savedBelowMap, onStation)
                }
            }
        }
    }
}

@Composable
private fun LineColumn(
    favoriteLines: List<Line>,
    otherLines: List<Line>,
    onLine: (Line) -> Unit,
    lineFilterLabel: String?,
    onLineFilter: () -> Unit,
    modifier: Modifier,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        if (lineFilterLabel != null) {
            LightText(
                lineFilterLabel,
                LightTextVariant.Superfine,
                lighten = true,
                modifier = Modifier
                    .lightClickable(onClickLabel = lineFilterLabel, onClick = onLineFilter)
                    .padding(vertical = 10.dp, horizontal = 4.dp),
            )
        } else {
            Spacer(Modifier.height(8.dp))
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            val gap = 10.dp
            val separatorSlots = if (favoriteLines.isNotEmpty() && otherLines.isNotEmpty()) 1 else 0
            val count = (favoriteLines.size + otherLines.size + separatorSlots).coerceAtLeast(1)
            val size = ((maxHeight - gap * (count - 1)) / count).coerceIn(28.dp, 48.dp)
            Column(
                verticalArrangement = Arrangement.spacedBy(gap),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                favoriteLines.forEach { line ->
                    LineBullet(line.id, size, Modifier.lightClickable(onClickLabel = line.name) { onLine(line) })
                }
                if (favoriteLines.isNotEmpty() && otherLines.isNotEmpty()) {
                    Box(
                        Modifier
                            .padding(vertical = 4.dp)
                            .width(size * 0.7f)
                            .height(1.dp)
                            .background(LightThemeTokens.colors.content.copy(alpha = 0.35f)),
                    )
                }
                otherLines.forEach { line ->
                    LineBullet(line.id, size, Modifier.lightClickable(onClickLabel = line.name) { onLine(line) })
                }
            }
        }
    }
}

@Composable
private fun Suggestion(locationOn: Boolean, locating: Boolean, nearby: NearbyStation?, onStation: (Station) -> Unit) {
    when {
        nearby != null -> Column(
            Modifier.fillMaxWidth().lightClickable(onClickLabel = "Open ${nearby.station.name}") { onStation(nearby.station) },
        ) {
            Label("NEAREST STATION")
            LightText(nearby.station.name, LightTextVariant.Detail, maxLines = 2, overflow = TextOverflow.Ellipsis)
            LightText(formatDistance(nearby.meters), LightTextVariant.Superfine, lighten = true)
            LineBullets(nearby.station.lines, size = 18.dp, modifier = Modifier.padding(top = 6.dp))
        }
        locationOn && locating -> LightText("Finding the nearest station…", LightTextVariant.Detail, lighten = true)
        locationOn -> LightText("Couldn't get your location. Pick a line to start.", LightTextVariant.Detail, lighten = true)
        else -> Column {
            LightText("Pick a line to start.", LightTextVariant.Detail)
            LightText(
                "Turn on the antenna to see the lines or stations nearest you.",
                LightTextVariant.Superfine,
                lighten = true,
            )
        }
    }
}

@Composable
private fun MapButton(onMap: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .border(BorderStroke(1.dp, LightThemeTokens.colors.content))
            .lightClickable(onClickLabel = "Open the map", onClick = onMap)
            .padding(vertical = 12.dp, horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LightIcon(LightIcons.MAP, size = 2f, contentDescription = "Map")
        LightText("MAP", LightTextVariant.Detail)
    }
}

@Composable
private fun LastViewed(station: Station, onStation: (Station) -> Unit) {
    Column(Modifier.fillMaxWidth().lightClickable(onClickLabel = "Open ${station.name}") { onStation(station) }) {
        Label("LAST VIEWED")
        LightText(station.name, LightTextVariant.Detail, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SavedStations(stations: List<Station>, onStation: (Station) -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Label("SAVED")
        stations.forEach { station ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .lightClickable(onClickLabel = "Open ${station.name}") { onStation(station) },
            ) {
                LightText(station.name, LightTextVariant.Detail, maxLines = 2, overflow = TextOverflow.Ellipsis)
                LineBullets(station.lines, size = 16.dp, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

@Composable
private fun Label(text: String) {
    LightText(text, LightTextVariant.Superfine, lighten = true, modifier = Modifier.padding(bottom = 2.dp))
}
