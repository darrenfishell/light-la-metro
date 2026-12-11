package io.github.darrenfishell.lametro.data

import io.github.darrenfishell.lametro.live.CanceledSummary
import io.github.darrenfishell.lametro.live.TripSnapshot
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

data class LineStatus(
    val line: String,
    /** Null when Metro has no live feed for the line (the busways). */
    val tripsReporting: Int?,
    val canceledTrips: Int,
    val skippedStops: Int,
)

/** Per-line health from one trip-updates snapshot, in map order. */
fun lineStatuses(index: MetroIndex, snapshot: TripSnapshot?): List<LineStatus> = index.lines.map { line ->
    if (line.isBusway || snapshot == null) return@map LineStatus(line.id, null, 0, 0)
    val trips = snapshot.trips.filter { it.trip.routeId == line.routeId }
    LineStatus(
        line = line.id,
        tripsReporting = trips.count { it.trip.scheduleRelationship != CANCELED },
        canceledTrips = trips.count { it.trip.scheduleRelationship == CANCELED },
        skippedStops = trips.sumOf { t -> t.stopTimeUpdate.count { it.scheduleRelationship == "SKIPPED" } },
    )
}

private val METRO_STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private val SUMMARY_FRESH_FOR: Duration = Duration.ofHours(36)

/** Metro's canceled-service report has been frozen for long stretches; only trust a recent one. */
fun CanceledSummary.isFresh(now: Instant): Boolean {
    val stamp = lastUpdated ?: return false
    val at = runCatching { LocalDateTime.parse(stamp, METRO_STAMP).atZone(METRO_ZONE).toInstant() }.getOrNull() ?: return false
    return Duration.between(at, now) < SUMMARY_FRESH_FOR
}
