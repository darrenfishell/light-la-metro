package io.github.darrenfishell.lametro

import io.github.darrenfishell.lametro.data.METRO_ZONE
import io.github.darrenfishell.lametro.data.MetroIndex
import io.github.darrenfishell.lametro.data.buildStationView
import io.github.darrenfishell.lametro.data.stationRouteAndStopIds
import io.github.darrenfishell.lametro.data.upcomingScheduled
import io.github.darrenfishell.lametro.proxy.parseStationDepartures
import io.github.darrenfishell.lametro.ui.stationStatusLine
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
    fun buswayPlatformsComeLastOnStationPage() {
        val view = buildStationView(index, station("7th Street / Metro Center"), now = Instant.parse("2026-12-10T20:00:00Z"))
        assertEquals(listOf("A", "E"), view.platforms[0].lines)
        assertEquals(listOf("B", "D"), view.platforms[1].lines)
        assertEquals(listOf("J"), view.platforms.last().lines)
        assertTrue(view.platforms.dropLast(1).none { it.lines.any { line -> line in setOf("G", "J") } })
        assertFalse(view.hasLive)
        assertTrue(view.platforms.flatMap { it.tracks }.flatMap { it.rows }.none { it.live })
    }

    @Test
    fun proxyDeparturesMergeRailAndBuswayAndSkipCancelled() {
        val now = Instant.parse("2026-12-18T03:00:00Z")
        val t1 = now.epochSecond + 180
        val t2 = now.epochSecond + 420
        val tJ = now.epochSecond + 240
        val json = """
            {
              "source": "transit",
              "fetched_at": ${now.epochSecond},
              "departures": [
                {"route_id": "802", "line": "B", "direction_id": 0, "stop_id": "80211", "epoch_seconds": $t1, "live": true, "cancelled": false},
                {"route_id": "802", "line": "B", "direction_id": 0, "stop_id": "80211", "epoch_seconds": $t2, "live": true, "cancelled": true},
                {"route_id": "910-13207", "line": "J", "direction_id": 0, "stop_id": "99999", "epoch_seconds": $tJ, "live": true, "cancelled": false}
              ]
            }
        """.trimIndent()
        val snap = parseStationDepartures(json, now)
        val mc = station("7th Street / Metro Center")
        val (routes, stops) = stationRouteAndStopIds(index, mc)
        assertTrue("802" in routes)
        assertTrue(stops.isNotEmpty())

        val view = buildStationView(index, mc, now, snap)
        assertTrue(view.hasLive)
        val allRows = view.platforms.flatMap { it.tracks }.flatMap { it.rows }
        assertTrue(allRows.any { it.line == "B" && it.epochSeconds == t1 && it.live })
        assertTrue(allRows.none { it.line == "B" && it.epochSeconds == t2 })
        // Busway feed suffix 910-13207 still matches bundled 910-13201.
        assertTrue(allRows.any { it.line == "J" && it.epochSeconds == tJ && it.live })
    }

    @Test
    fun stationStatusLineReflectsLiveAndFailedStates() {
        val now = Instant.parse("2026-12-10T20:00:00Z")
        val base = buildStationView(index, station("Hollywood / Highland"), now)
        assertTrue(stationStatusLine(base.copy(hasLive = true), FetchState.Ok, now).startsWith("Live · as of"))
        val failed = stationStatusLine(base.copy(hasLive = true), FetchState.Failed, now)
        assertTrue("failed" in failed.lowercase())
        assertFalse(failed.startsWith("Live ·"))
    }

    @Test
    fun relativeArrivalLabelUsesPlusMinutesOrUnderOne() {
        val now = Instant.parse("2026-12-10T20:00:00Z")
        assertEquals("<1 min", io.github.darrenfishell.lametro.data.relativeArrivalLabel(now.epochSecond + 45, now))
        assertEquals("(+1)", io.github.darrenfishell.lametro.data.relativeArrivalLabel(now.epochSecond + 60, now))
        assertEquals("(+12)", io.github.darrenfishell.lametro.data.relativeArrivalLabel(now.epochSecond + 12 * 60 + 30, now))
    }
}
