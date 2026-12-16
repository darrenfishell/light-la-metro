package io.github.darrenfishell.lametro.data

import io.github.darrenfishell.lametro.live.TripSnapshot
import io.github.darrenfishell.lametro.live.epochSeconds
import java.time.Instant

data class DepartureRow(
    val line: String,
    val destination: String,
    val epochSeconds: Long,
    val live: Boolean,
    /** Next station, shown when lines split after this station. */
    val via: String?,
)

data class TrackView(
    val title: String,
    val split: Boolean,
    val lines: List<String>,
    val rows: List<DepartureRow>,
)

data class PlatformView(
    val title: String?,
    val lines: List<String>,
    val tracks: List<TrackView>,
    val transfers: List<TransferHint>,
)

data class StationView(
    val station: Station,
    val platforms: List<PlatformView>,
    /** True when at least one row came from live predictions. */
    val hasLive: Boolean,
)

private const val PER_SERVICE = 3
internal const val CANCELED = "CANCELED"
private const val LATE_GRACE_SECONDS = 30

fun buildStationView(index: MetroIndex, station: Station, snapshot: TripSnapshot?, now: Instant): StationView {
    val multiPlatform = station.platforms.size > 1
    var anyLive = false
    // Rail platforms keep their Upper/Lower order; busway platforms sink to the bottom.
    val platforms = station.platforms
        .sortedBy { if (it.mode == "busway") 1 else 0 }
        .map { platform ->
            val tracks = platform.tracks.map { track ->
                val nextNames = track.services.map { index.stationName(it.next) }.distinct()
                val rows = track.services.flatMap { service ->
                    val live = liveRows(index, service, snapshot, now)
                    if (live.isNotEmpty()) anyLive = true
                    live.ifEmpty { scheduledRows(index, service, now) }
                        .map { if (track.split) it.copy(via = index.stationName(service.next)) else it }
                }.sortedBy { it.epochSeconds }
                TrackView(
                    title = "toward " + nextNames.joinToString(" or "),
                    split = track.split,
                    lines = track.services.map { it.line }.distinct(),
                    rows = rows.take(maxOf(4, track.services.size * 2)),
                )
            }
            PlatformView(
                title = if (multiPlatform) platform.label ?: (platform.lines.joinToString(" ") + " platform") else null,
                lines = platform.lines,
                tracks = tracks,
                transfers = index.transfersFrom(station, platform),
            )
        }
    return StationView(station, platforms, anyLive)
}

private fun liveRows(index: MetroIndex, service: Service, snapshot: TripSnapshot?, now: Instant): List<DepartureRow> {
    if (snapshot == null) return emptyList()
    val line = index.line(service.line) ?: return emptyList()
    if (line.isBusway) return emptyList()
    return snapshot.trips.asSequence()
        .filter { it.trip.routeId == line.routeId && it.trip.directionId == service.dir }
        .filter { it.trip.scheduleRelationship != CANCELED }
        .mapNotNull { update ->
            val stop = update.stopTimeUpdate.firstOrNull { it.stopId == service.stopId } ?: return@mapNotNull null
            if (stop.scheduleRelationship == "SKIPPED") return@mapNotNull null
            val at = stop.epochSeconds() ?: return@mapNotNull null
            if (at < now.epochSecond - LATE_GRACE_SECONDS) return@mapNotNull null
            DepartureRow(service.line, index.stationName(service.terminus), at, live = true, via = null)
        }
        .sortedBy { it.epochSeconds }
        .take(PER_SERVICE)
        .toList()
}

private fun scheduledRows(index: MetroIndex, service: Service, now: Instant): List<DepartureRow> =
    upcomingScheduled(service.schedule, now, PER_SERVICE).map {
        DepartureRow(service.line, index.stationName(service.terminus), it.epochSeconds, live = false, via = null)
    }

fun minutesUntil(epochSeconds: Long, now: Instant): Long = ((epochSeconds - now.epochSecond) / 60).coerceAtLeast(0)

/** Relative arrival shown next to the clock time: `(+12)` or `<1 min`. */
fun relativeArrivalLabel(epochSeconds: Long, now: Instant): String {
    val minutes = minutesUntil(epochSeconds, now)
    return if (minutes < 1) "<1 min" else "(+$minutes)"
}
