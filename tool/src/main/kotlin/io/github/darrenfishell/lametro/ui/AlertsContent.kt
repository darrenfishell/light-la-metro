package io.github.darrenfishell.lametro.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import io.github.darrenfishell.lametro.data.METRO_ZONE
import io.github.darrenfishell.lametro.data.MetroIndex
import io.github.darrenfishell.lametro.data.LineStatus
import io.github.darrenfishell.lametro.data.formatClock
import io.github.darrenfishell.lametro.data.isFresh
import io.github.darrenfishell.lametro.data.lineStatuses
import io.github.darrenfishell.lametro.live.CanceledSummary
import io.github.darrenfishell.lametro.live.TripSnapshot
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val DATE = DateTimeFormatter.ofPattern("MMM d, yyyy")

@Composable
fun AlertsContent(
    index: MetroIndex,
    snapshot: TripSnapshot?,
    liveState: FetchState,
    summary: CanceledSummary?,
    now: Instant,
    onAbout: () -> Unit,
) {
    LightScrollView(Modifier.fillMaxSize().padding(horizontal = 1f.gridUnitsAsDp())) {
        SectionHeader("Service now")
        when {
            snapshot == null && liveState == FetchState.Failed ->
                LightText("Could not reach Metro. Tap refresh to try again.", LightTextVariant.Detail, lighten = true)
            snapshot == null ->
                LightText("Checking with Metro…", LightTextVariant.Detail, lighten = true)
            else -> {
                lineStatuses(index, snapshot).forEach { StatusRow(it) }
                Spacer(Modifier.height(6.dp))
                LightText(
                    "Live rail feed as of ${formatClock(snapshot.fetchedAt.epochSecond)}",
                    LightTextVariant.Superfine,
                    lighten = true,
                )
            }
        }
        when {
            summary != null && summary.isFresh(now) -> LightText(
                "Metro canceled-trip report: ${summary.total} systemwide (${summary.lastUpdated})",
                LightTextVariant.Superfine,
                lighten = true,
            )
            summary != null -> LightText(
                "Metro's daily canceled-trip report is out of date (last ${summary.lastUpdated}), so it is not shown.",
                LightTextVariant.Superfine,
                lighten = true,
            )
        }

        Spacer(Modifier.height(1f.gridUnitsAsDp()))
        SectionHeader("Schedule data")
        val today = now.atZone(METRO_ZONE).toLocalDate()
        LightText(
            "Built ${index.data.generatedAt.take(10)} from Metro GTFS",
            LightTextVariant.Superfine,
            lighten = true,
        )
        index.data.feeds["busway"]?.end?.takeIf { it.length == 8 }?.let { raw ->
            val end = LocalDate.parse(raw, DateTimeFormatter.BASIC_ISO_DATE)
            val text = if (end.isBefore(today)) {
                "Busway schedule expired ${end.format(DATE)} · update the tool"
            } else {
                "Busway schedule valid through ${end.format(DATE)}"
            }
            LightText(text, LightTextVariant.Superfine, lighten = !end.isBefore(today))
        }
        LightText("Rail arrivals are live when Metro reports them", LightTextVariant.Superfine, lighten = true)

        Spacer(Modifier.height(1f.gridUnitsAsDp()))
        Row(
            Modifier.fillMaxWidth().lightClickable(onClickLabel = "About, data and privacy", onClick = onAbout).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LightText("About, data & privacy", LightTextVariant.Detail, modifier = Modifier.weight(1f))
            LightIcon(LightIcons.ARROW_RIGHT, size = 1.4f, contentDescription = null)
        }
        Spacer(Modifier.height(1f.gridUnitsAsDp()))
    }
}

@Composable
private fun StatusRow(status: LineStatus) {
    val reporting = status.tripsReporting
    val text = when {
        reporting == null -> "Scheduled only · no live bus data"
        status.canceledTrips > 0 -> plural(status.canceledTrips, "canceled trip")
        reporting == 0 -> "No trains reporting"
        else -> plural(reporting, "train") + " running"
    }
    val extra = listOfNotNull(
        if (status.canceledTrips > 0 && reporting != null) plural(reporting, "train") + " running" else null,
        if (status.skippedStops > 0) plural(status.skippedStops, "skipped stop") else null,
    ).joinToString(" · ")
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LineBullet(status.line, size = 22.dp)
        androidx.compose.foundation.layout.Column {
            val alert = status.canceledTrips > 0 || status.skippedStops > 0
            LightText(text, LightTextVariant.Detail, lighten = !alert)
            if (extra.isNotEmpty()) LightText(extra, LightTextVariant.Superfine, lighten = true)
        }
    }
}

private fun plural(n: Int, noun: String) = if (n == 1) "1 $noun" else "$n ${noun}s"

@Composable
internal fun SectionHeader(text: String) {
    LightText(text, LightTextVariant.Detail, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
    Box(Modifier.fillMaxWidth().height(1.dp).background(LightThemeTokens.colors.content))
    Spacer(Modifier.height(6.dp))
}
