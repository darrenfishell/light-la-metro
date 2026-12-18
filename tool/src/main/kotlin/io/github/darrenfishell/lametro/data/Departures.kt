package io.github.darrenfishell.lametro.data

import io.github.darrenfishell.lametro.proxy.StationLiveSnapshot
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
    /** True when at least one row came from a real-time prediction. */
    val hasLive: Boolean,
)

private const val PER_SERVICE = 3
private const val LATE_GRACE_SECONDS = 30

fun stationRouteAndStopIds(index: MetroIndex, station: Station): Pair<Set<String>, Set<String>> {
    val routeIds = linkedSetOf<String>()
    val stopIds = linkedSetOf<String>()
    for (platform in station.platforms) {
        for (track in platform.tracks) {
            for (service in track.services) {
                index.line(service.line)?.let { routeIds += it.routeId }
                stopIds += service.stopId
            }
        }
    }
    return routeIds to stopIds
}

fun buildStationView(
    index: MetroIndex,
    station: Station,
    now: Instant,
    liveSnapshot: StationLiveSnapshot? = null,
): StationView {
    val multiPlatform = station.platforms.size > 1
    var anyLive = false
    // Rail platforms keep their Upper/Lower order; busway platforms sink to the bottom.
    val platforms = station.platforms
        .sortedBy { if (it.mode == "busway") 1 else 0 }
        .map { platform ->
            val tracks = platform.tracks.map { track ->
                val nextNames = track.services.map { index.stationName(it.next) }.distinct()
                val rows = track.services.flatMap { service ->
                    val fromProxy = proxyRows(index, service, liveSnapshot, now)
                    if (fromProxy.any { it.live }) anyLive = true
                    fromProxy.ifEmpty { scheduledRows(index, service, now) }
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
    return StationView(station, platforms, hasLive = anyLive)
}

private fun proxyRows(
    index: MetroIndex,
    service: Service,
    snapshot: StationLiveSnapshot?,
    now: Instant,
): List<DepartureRow> {
    if (snapshot == null || snapshot.departures.isEmpty()) return emptyList()
    val line = index.line(service.line) ?: return emptyList()
    val wantRoute = normalizeRouteId(line.routeId)
    val cutoff = now.epochSecond - LATE_GRACE_SECONDS

    val matched = snapshot.departures.asSequence()
        .filter { !it.cancelled }
        .filter { it.epochSeconds >= cutoff }
        .filter { dep ->
            val routeMatches =
                (dep.routeId.isNotEmpty() && normalizeRouteId(dep.routeId) == wantRoute) ||
                    dep.line.equals(service.line, ignoreCase = true)
            routeMatches && dep.directionId == service.dir
        }
        .toList()

    if (matched.isEmpty()) return emptyList()
    // Prefer exact stop_id matches when available; fall back to route+dir when upstream uses a
    // slightly newer GTFS stop_id for the same station.
    val byStop = matched.filter { it.stopId == service.stopId }
    val chosen = byStop.ifEmpty { matched }
    return chosen
        .sortedBy { it.epochSeconds }
        .take(PER_SERVICE)
        .map { dep ->
            DepartureRow(
                line = service.line,
                destination = index.stationName(service.terminus),
                epochSeconds = dep.epochSeconds,
                live = dep.live,
                via = null,
            )
        }
}

private fun normalizeRouteId(id: String): String {
    val dash = id.indexOf('-')
    return if (dash > 0) id.substring(0, dash) else id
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
