package io.github.darrenfishell.lametro.data

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

val METRO_ZONE: ZoneId = ZoneId.of("America/Los_Angeles")

fun dayType(date: LocalDate): String = when (date.dayOfWeek) {
    DayOfWeek.SATURDAY -> "Saturday"
    DayOfWeek.SUNDAY -> "Sunday"
    else -> "Weekday"
}

/** A scheduled departure, as epoch seconds. */
data class ScheduledDeparture(val epochSeconds: Long)

/**
 * Next scheduled departures from [schedule] after [now]. Times past 24:00 belong to the
 * previous service day, so yesterday's late trips are checked too.
 */
fun upcomingScheduled(schedule: Map<String, List<Int>>, now: Instant, limit: Int): List<ScheduledDeparture> {
    val local = ZonedDateTime.ofInstant(now, METRO_ZONE)
    val today = local.toLocalDate()
    val out = mutableListOf<Long>()
    for (serviceDay in listOf(today.minusDays(1), today)) {
        val midnight = serviceDay.atStartOfDay(METRO_ZONE).toEpochSecond()
        val times = schedule[dayType(serviceDay)] ?: continue
        for (minutes in times) {
            val at = midnight + minutes * 60L
            if (at >= now.epochSecond) out += at
        }
    }
    return out.sorted().distinct().take(limit).map(::ScheduledDeparture)
}

fun formatClock(epochSeconds: Long): String {
    val t = ZonedDateTime.ofInstant(Instant.ofEpochSecond(epochSeconds), METRO_ZONE)
    val hour = if (t.hour % 12 == 0) 12 else t.hour % 12
    val suffix = if (t.hour < 12) "AM" else "PM"
    return "%d:%02d %s".format(hour, t.minute, suffix)
}
