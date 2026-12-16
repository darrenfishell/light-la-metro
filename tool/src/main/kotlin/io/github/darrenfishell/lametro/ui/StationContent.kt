package io.github.darrenfishell.lametro.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import io.github.darrenfishell.lametro.FetchState
import io.github.darrenfishell.lametro.data.DepartureRow
import io.github.darrenfishell.lametro.data.PlatformView
import io.github.darrenfishell.lametro.data.StationView
import io.github.darrenfishell.lametro.data.TrackView
import io.github.darrenfishell.lametro.data.TransferHint
import io.github.darrenfishell.lametro.data.formatClock
import io.github.darrenfishell.lametro.data.relativeArrivalLabel
import java.time.Instant

@Composable
fun StationContent(
    view: StationView,
    now: Instant,
    liveState: FetchState,
    liveAt: Instant?,
    onRefresh: (() -> Unit)? = null,
) {
    LightScrollView(Modifier.fillMaxSize().padding(horizontal = 1f.gridUnitsAsDp())) {
        view.platforms.forEachIndexed { i, platform ->
            if (i > 0) Spacer(Modifier.height(0.8f.gridUnitsAsDp()))
            PlatformSection(platform, now)
        }
        view.station.transferNote?.let {
            LightText(it, LightTextVariant.Superfine, lighten = true, modifier = Modifier.padding(top = 8.dp))
        }
        Spacer(Modifier.height(0.6f.gridUnitsAsDp()))
        LightText(
            statusLine(view, liveState, liveAt),
            LightTextVariant.Superfine,
            lighten = true,
            modifier = Modifier
                .padding(bottom = 1f.gridUnitsAsDp())
                .then(
                    if (onRefresh != null) {
                        Modifier.lightClickable(onClickLabel = "Refresh live arrivals", onClick = onRefresh)
                    } else {
                        Modifier
                    },
                ),
        )
    }
}

internal fun statusLine(view: StationView, liveState: FetchState, liveAt: Instant?): String {
    val buswayOnly = view.station.lines.all { it in BUSWAY_LINES }
    return when {
        buswayOnly -> "Busway · scheduled times (no live bus data yet)"
        liveState == FetchState.Loading && liveAt == null -> "Getting live arrivals…"
        // A failed refresh must not keep claiming "Live" just because an older snapshot exists.
        liveState == FetchState.Failed && liveAt != null ->
            "Live update failed · times as of ${formatClock(liveAt.epochSecond)}"
        liveState == FetchState.Failed -> "Live data unavailable · showing scheduled times"
        view.hasLive && liveAt != null -> "Live · as of ${formatClock(liveAt.epochSecond)}" +
            if (liveState == FetchState.Loading) " · updating…" else ""
        else -> "No live trains reported here · showing scheduled times"
    }
}

@Composable
private fun PlatformSection(platform: PlatformView, now: Instant) {
    val colors = LightThemeTokens.colors
    platform.title?.let { title ->
        Row(
            Modifier.fillMaxWidth().padding(bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LineBullets(platform.lines, size = 18.dp)
            Spacer(Modifier.width(8.dp))
            LightText(title, LightTextVariant.Detail, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.content))
        Spacer(Modifier.height(6.dp))
    }
    platform.tracks.forEach { TrackSection(it, now) }
    platform.transfers.forEach { TransferRow(it) }
}

@Composable
private fun TrackSection(track: TrackView, now: Instant) {
    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        LightText(track.title, LightTextVariant.Detail, lighten = true, maxLines = 2)
        if (track.split) {
            LightText("Same track · lines split after this stop", LightTextVariant.Superfine, lighten = true)
        }
        Spacer(Modifier.height(4.dp))
        if (track.rows.isEmpty()) {
            LightText("No more departures today", LightTextVariant.Detail, lighten = true)
        }
        track.rows.forEach { DepartureLine(it, now) }
    }
}

@Composable
private fun DepartureLine(row: DepartureRow, now: Instant) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LineBullet(row.line, size = 20.dp)
        Column(Modifier.weight(1f)) {
            LightText(row.destination, LightTextVariant.Detail, maxLines = 1, overflow = TextOverflow.Ellipsis)
            row.via?.let { LightText("via $it", LightTextVariant.Superfine, lighten = true, maxLines = 1) }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            LightText(
                formatClock(row.epochSeconds),
                LightTextVariant.Detail,
                lighten = !row.live,
            )
            LightText(
                relativeArrivalLabel(row.epochSeconds, now),
                LightTextVariant.Detail,
                lighten = true,
            )
        }
    }
}

@Composable
private fun TransferRow(hint: TransferHint) {
    Row(
        Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val icon = when {
            hint.levelStep == null || hint.levelStep == 0 -> LightIcons.DIRECTIONS_PEDESTRIAN
            hint.levelStep > 0 -> LightIcons.UP
            else -> LightIcons.DOWN
        }
        val where = when (hint.levelStep) {
            null -> hint.label ?: ""
            0 -> "same level" + (hint.label?.let { " · $it" } ?: "")
            else -> (if (hint.levelStep > 0) "up · " else "down · ") + (hint.label ?: "")
        }
        val transferDesc = buildString {
            append("Transfer to ")
            append(hint.lines.joinToString(" and ") { "$it Line" })
            if (where.isNotEmpty()) append(", $where")
        }
        LightIcon(icon, size = 1.4f, contentDescription = transferDesc)
        LightText("Transfer", LightTextVariant.Detail)
        LineBullets(hint.lines, size = 16.dp)
        LightText(where, LightTextVariant.Superfine, lighten = true, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
