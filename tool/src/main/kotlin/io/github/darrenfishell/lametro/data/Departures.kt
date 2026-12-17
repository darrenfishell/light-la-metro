package io.github.darrenfishell.lametro.data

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
    /** Reserved for a future live feed; always false while schedule-only. */
    val hasLive: Boolean,
)

private const val PER_SERVICE = 3

fun buildStationView(index: MetroIndex, station: Station, now: Instant): StationView {
    val multiPlatform = station.platforms.size > 1
    // Rail platforms keep their Upper/Lower order; busway platforms sink to the bottom.
    val platforms = station.platforms
        .sortedBy { if (it.mode == "busway") 1 else 0 }
        .map { platform ->
            val tracks = platform.tracks.map { track ->
                val nextNames = track.services.map { index.stationName(it.next) }.distinct()
                val rows = track.services.flatMap { service ->
                    scheduledRows(index, service, now)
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
    return StationView(station, platforms, hasLive = false)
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
