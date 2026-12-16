package io.github.darrenfishell.lametro

import io.github.darrenfishell.lametro.FetchState
import io.github.darrenfishell.lametro.data.MetroIndex
import io.github.darrenfishell.lametro.data.METRO_ZONE
import io.github.darrenfishell.lametro.data.buildStationView
import io.github.darrenfishell.lametro.data.isFresh
import io.github.darrenfishell.lametro.data.lineStatuses
import io.github.darrenfishell.lametro.data.upcomingScheduled
import io.github.darrenfishell.lametro.live.TripSnapshot
import io.github.darrenfishell.lametro.live.epochSeconds
import io.github.darrenfishell.lametro.live.parseCanceledSummary
import io.github.darrenfishell.lametro.live.parseTripMessage
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MetroDataTest {
    private val index = MetroIndex.parse(File("src/main/assets/metro.json").readBytes())

    private fun station(name: String) = assertNotNull(index.stations.firstOrNull { it.name == name }, name)

    @Test
    fun singleLineStationHasTwoTracks() {
        val s = station("Hollywood / Highland")
        assertEquals(listOf("B"), s.lines)
        assertEquals(1, s.platforms.size)
        assertEquals(2, s.platforms[0].tracks.size)
    }

    @Test
    fun sharedTrunkStationGroupsBothLinesPerTrack() {
        val s = station("Pershing Square")
        val rail = s.platforms.first { it.lines == listOf("B", "D") }
        assertEquals(2, rail.tracks.size)
        assertTrue(rail.tracks.all { t -> t.services.map { it.line }.toSet() == setOf("B", "D") && !t.split })
    }

    @Test
    fun splitStationMarksDivergingTrack() {
        val s = station("Pico")
        val rail = s.platforms.first { it.lines == listOf("A", "E") }
        assertEquals(listOf(false, true), rail.tracks.map { it.split }.sorted())
    }

    @Test
    fun crossingStationStacksPlatformsWithTransfers() {
        val s = station("7th Street / Metro Center")
        val upper = s.platforms.first { it.lines == listOf("A", "E") }
        val lower = s.platforms.first { it.lines == listOf("B", "D") }
        val hint = index.transfersFrom(s, upper).first { it.lines == listOf("B", "D") }
        assertEquals(-1, hint.levelStep)
        assertEquals(1, index.transfersFrom(s, lower).first { it.lines == listOf("A", "E") }.levelStep)
    }

    @Test
    fun nearbyRecordsAreMergedIntoOneStation() {
        assertEquals(listOf("E", "K"), station("Expo / Crenshaw").lines)
        assertTrue("J" in station("Union").lines)
    }

    @Test
    fun nearestStationToMetroCenter() {
        assertEquals("7th Street / Metro Center", index.nearest(34.0486, -118.2587).first().first.name)
    }

    @Test
    fun everyMappedStationHasSchematicPosition() {
        val missing = index.stations.filter { !it.minor && it.sx == null }.map { it.name }
        assertTrue(missing.isEmpty(), "missing: $missing")
    }

    @Test
    fun scheduleWrapsPastMidnight() {
        val schedule = mapOf("Weekday" to listOf(23 * 60 + 50, 24 * 60 + 20), "Saturday" to listOf(6 * 60))
        // Saturday 00:05 should still see Friday's 24:20 trip.
        val now = LocalDateTime.of(2026, 12, 12, 0, 5).atZone(METRO_ZONE).toInstant()
        val next = upcomingScheduled(schedule, now, 2)
        assertEquals(2, next.size)
        assertEquals(15 * 60L, next[0].epochSeconds - now.epochSecond)
    }

    @Test
    fun liveSnapshotFillsRowsAtMetroCenter() {
        val trips = File("src/test/resources/rail_trip_updates.jsonl").readLines()
            .mapNotNull { parseTripMessage(it)?.tripUpdate }
        assertTrue(trips.isNotEmpty())
        val earliest = trips.flatMap { it.stopTimeUpdate }.mapNotNull { it.epochSeconds() }.min()
        val now = Instant.ofEpochSecond(earliest - 60)
        val view = buildStationView(index, station("7th Street / Metro Center"), TripSnapshot(now, trips), now)
        assertTrue(view.hasLive)
        assertTrue(view.platforms.flatMap { it.tracks }.flatMap { it.rows }.any { it.live })
        val termini = index.lines.flatMap { l -> l.directions.map { index.stationName(it.terminus) } }.toSet()
        assertTrue(view.platforms.flatMap { it.tracks }.flatMap { it.rows }.all { it.destination in termini })
    }

    @Test
    fun parsesCanceledSummary() {
        val summary = parseCanceledSummary(File("src/test/resources/canceled_summary.json").readText(), Instant.EPOCH)
        assertTrue(summary.total > 0)
        assertTrue(summary.byLine.isNotEmpty())
    }

    @Test
    fun canceledTripsAreCountedAndHiddenFromDepartures() {
        val trips = File("src/test/resources/rail_trip_updates.jsonl").readLines()
            .mapNotNull { parseTripMessage(it)?.tripUpdate }
        val earliest = trips.flatMap { it.stopTimeUpdate }.mapNotNull { it.epochSeconds() }.min()
        val now = Instant.ofEpochSecond(earliest - 60)
        val canceled = trips.map { it.copy(trip = it.trip.copy(scheduleRelationship = "CANCELED")) }

        val statuses = lineStatuses(index, TripSnapshot(now, canceled))
        val reporting = lineStatuses(index, TripSnapshot(now, trips))
        assertEquals(trips.size, statuses.sumOf { it.canceledTrips })
        assertEquals(trips.size, reporting.sumOf { it.tripsReporting ?: 0 })
        assertEquals(null, statuses.first { it.line == "J" }.tripsReporting)

        val view = buildStationView(index, station("7th Street / Metro Center"), TripSnapshot(now, canceled), now)
        assertTrue(view.platforms.flatMap { it.tracks }.flatMap { it.rows }.none { it.live })
    }

    @Test
    fun staleCanceledReportIsNotTrusted() {
        val summary = parseCanceledSummary(File("src/test/resources/canceled_summary.json").readText(), Instant.EPOCH)
        val now = LocalDateTime.of(2026, 12, 10, 12, 0).atZone(METRO_ZONE).toInstant()
        assertTrue(!summary.copy(lastUpdated = "2022-10-04 15:56").isFresh(now))
        assertTrue(summary.copy(lastUpdated = "2026-12-10 06:00").isFresh(now))
    }

    @Test
    fun ignoresErrorFrames() {
        assertEquals(null, parseTripMessage("Error: upstream timeout"))
    }

    @Test
    fun buswayPlatformsComeLastOnStationPage() {
        val view = buildStationView(index, station("7th Street / Metro Center"), snapshot = null, now = Instant.parse("2026-12-10T20:00:00Z"))
        assertEquals(listOf("A", "E"), view.platforms[0].lines)
        assertEquals(listOf("B", "D"), view.platforms[1].lines)
        assertEquals(listOf("J"), view.platforms.last().lines)
        assertTrue(view.platforms.dropLast(1).none { it.lines.any { line -> line in setOf("G", "J") } })
    }

    @Test
    fun failedLiveRefreshDoesNotClaimLive() {
        val view = buildStationView(index, station("Hollywood / Highland"), snapshot = null, now = Instant.parse("2026-12-10T20:00:00Z"))
        val withPrior = view.copy(hasLive = true)
        val at = Instant.parse("2026-12-10T19:55:00Z")
        val line = io.github.darrenfishell.lametro.ui.statusLine(withPrior, FetchState.Failed, at)
        assertTrue("failed" in line.lowercase() || "unavailable" in line.lowercase(), line)
        assertTrue("Live ·" !in line, line)
    }

    @Test
    fun relativeArrivalLabelUsesPlusMinutesOrUnderOne() {
        val now = Instant.parse("2026-12-10T20:00:00Z")
        assertEquals("<1 min", io.github.darrenfishell.lametro.data.relativeArrivalLabel(now.epochSecond + 45, now))
        assertEquals("(+1)", io.github.darrenfishell.lametro.data.relativeArrivalLabel(now.epochSecond + 60, now))
        assertEquals("(+12)", io.github.darrenfishell.lametro.data.relativeArrivalLabel(now.epochSecond + 12 * 60 + 30, now))
    }
}
