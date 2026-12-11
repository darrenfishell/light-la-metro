package io.github.darrenfishell.lametro.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
 * The landing page: every line as a tappable icon down the left, and a map button on the right. With
 * location on, the icons narrow to the lines serving the nearest station, which is suggested as a
 * starting point. Nothing here opens a station until the user chooses one.
 */
@Composable
fun LandingContent(
    index: MetroIndex,
    locationOn: Boolean,
    locating: Boolean,
    nearby: NearbyStation?,
    allLines: Boolean,
    lastViewed: Station?,
    onLine: (Line) -> Unit,
    onStation: (Station) -> Unit,
    onMap: () -> Unit,
    onAllLines: (Boolean) -> Unit,
) {
    val narrowed = nearby != null && !allLines
    val lines = if (narrowed) index.lines.filter { it.id in nearby!!.station.lines } else index.lines

    Row(Modifier.fillMaxSize().padding(horizontal = 1f.gridUnitsAsDp())) {
        LineColumn(lines, onLine, Modifier.fillMaxHeight().width(3.5f.gridUnitsAsDp()))
        LightScrollView(Modifier.weight(1f).padding(start = 1f.gridUnitsAsDp())) {
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
                Suggestion(locationOn, locating, nearby, onStation)
                if (nearby != null && (narrowed || allLines)) {
                    LinkText(if (narrowed) "ALL LINES" else "NEAR ME") { onAllLines(narrowed) }
                }
                MapButton(onMap)
                lastViewed?.takeIf { it.id != nearby?.station?.id }?.let { LastViewed(it, onStation) }
            }
        }
    }
}

@Composable
private fun LineColumn(lines: List<Line>, onLine: (Line) -> Unit, modifier: Modifier) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val gap = 10.dp
        val count = lines.size.coerceAtLeast(1)
        // Grow the icons to fill the column, within a size that still reads as a tap target.
        val size = ((maxHeight - gap * (count - 1)) / count).coerceIn(30.dp, 52.dp)
        Column(verticalArrangement = Arrangement.spacedBy(gap), horizontalAlignment = Alignment.CenterHorizontally) {
            lines.forEach { line ->
                LineBullet(line.id, size, Modifier.lightClickable(onClickLabel = line.name) { onLine(line) })
            }
        }
    }
}

@Composable
private fun Suggestion(locationOn: Boolean, locating: Boolean, nearby: NearbyStation?, onStation: (Station) -> Unit) {
    when {
        nearby != null -> Column(Modifier.fillMaxWidth().lightClickable { onStation(nearby.station) }) {
            Label("NEAREST STATION")
            LightText(nearby.station.name, LightTextVariant.Detail, maxLines = 2, overflow = TextOverflow.Ellipsis)
            LightText(formatDistance(nearby.meters), LightTextVariant.Superfine, lighten = true)
            LineBullets(nearby.station.lines, size = 18.dp, modifier = Modifier.padding(top = 6.dp))
        }
        locationOn && locating -> LightText("Finding the nearest station…", LightTextVariant.Detail, lighten = true)
        locationOn -> LightText("Couldn't get your location. Pick a line to start.", LightTextVariant.Detail, lighten = true)
        else -> Column {
            LightText("Pick a line to start.", LightTextVariant.Detail)
            LightText("Turn on the antenna above to see the lines near you.", LightTextVariant.Superfine, lighten = true)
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
        LightIcon(LightIcons.MAP, size = 2f, contentDescription = null)
        LightText("MAP", LightTextVariant.Detail)
    }
}

@Composable
private fun LastViewed(station: Station, onStation: (Station) -> Unit) {
    Column(Modifier.fillMaxWidth().lightClickable { onStation(station) }) {
        Label("LAST VIEWED")
        LightText(station.name, LightTextVariant.Detail, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun LinkText(text: String, onClick: () -> Unit) {
    LightText(text, LightTextVariant.Superfine, modifier = Modifier.lightClickable(onClick = onClick).padding(vertical = 6.dp))
}

@Composable
private fun Label(text: String) {
    LightText(text, LightTextVariant.Superfine, lighten = true, modifier = Modifier.padding(bottom = 2.dp))
}
