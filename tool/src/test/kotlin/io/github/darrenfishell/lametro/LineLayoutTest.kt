package io.github.darrenfishell.lametro

import io.github.darrenfishell.lametro.data.Compass
import io.github.darrenfishell.lametro.data.MetroIndex
import io.github.darrenfishell.lametro.data.lineLayout
import io.github.darrenfishell.lametro.data.matchStationsWildcard
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LineLayoutTest {
    private val index = MetroIndex.parse(File("src/main/assets/metro.json").readBytes())

    @Test
    fun aLineRunsEastWestToUnionThenNorthSouthToLongBeach() {
        val layout = index.lineLayout("A")
        assertEquals("Pomona North", layout.stations.first().name)
        assertEquals("Downtown Long Beach", layout.stations.last().name)

        assertEquals(2, layout.sections.size)
        assertEquals(Compass.East to Compass.West, layout.sections[0].top to layout.sections[0].bottom)
        assertEquals(Compass.North to Compass.South, layout.sections[1].top to layout.sections[1].bottom)

        val union = assertNotNull(layout.pivotIndex(0))
        assertEquals("Union", layout.stations[union].name)
        assertNull(layout.pivotIndex(1))
        // Union is the west end of the east-west stretch and the north end of the north-south one.
        assertTrue(layout.stations.indexOfFirst { it.name == "Sierra Madre Villa" } < union)
        assertTrue(layout.stations.indexOfFirst { it.name == "Pico" } > union)
    }

    @Test
    fun everyLineListsItsNorthOrEastEndFirst() {
        val topTerminus = mapOf(
            "A" to "Pomona North", "B" to "North Hollywood", "C" to "Norwalk", "D" to "Union",
            "E" to "Atlantic", "K" to "Expo / Crenshaw", "G" to "North Hollywood", "J" to "El Monte",
        )
        for (line in index.lines) {
            val layout = index.lineLayout(line.id)
            assertEquals(topTerminus.getValue(line.id), layout.stations.first().name, line.id)
            // Every pivot named in the table must exist on its line, or its captions would be dropped.
            layout.sections.indices.forEach { i ->
                if (layout.sections[i].endsAt != null) assertNotNull(layout.pivotIndex(i), line.id)
            }
        }
    }

    @Test
    fun flippedALinePutsLongBeachOnTop() {
        val layout = index.lineLayout("A").flipped()
        assertEquals("Downtown Long Beach", layout.stations.first().name)
        assertEquals("Pomona North", layout.stations.last().name)
        assertEquals(Compass.South, layout.sections[0].top)
        assertEquals(Compass.North, layout.sections[0].bottom)
        assertEquals("Union", layout.stations[layout.pivotIndex(0)!!].name)
        assertEquals(Compass.West, layout.sections[1].top)
        assertEquals(Compass.East, layout.sections[1].bottom)
    }

    @Test
    fun startingAtStationShowsLineFromThereAndFlipGoesOtherWay() {
        val base = index.lineLayout("A")
        val pico = base.stations.first { it.name == "Pico" }
        val fromPico = base.startingAt(pico.id)
        assertEquals("Pico", fromPico.stations.first().name)
        assertEquals("Downtown Long Beach", fromPico.stations.last().name)
        assertEquals(1, fromPico.sections.size)
        assertEquals(Compass.North, fromPico.sections[0].top)

        val otherWay = base.flipped().startingAt(pico.id)
        assertEquals("Pico", otherWay.stations.first().name)
        assertEquals("Pomona North", otherWay.stations.last().name)
        assertTrue(otherWay.stations.any { it.name == "Union" })
    }

    @Test
    fun stationWildcardMatchesSubstringAndGlobTokens() {
        val a = index.lineLayout("A").stations
        val beach = matchStationsWildcard("beach", a)
        assertTrue(beach.any { it.name.contains("Long Beach", ignoreCase = true) })

        val picoGlob = matchStationsWildcard("*pico*", a)
        assertEquals(listOf("Pico"), picoGlob.map { it.name })

        val multi = matchStationsWildcard("7th street", a)
        assertTrue(multi.any { it.name.startsWith("7th Street") })

        // Hollywood is B Line — substring wildcards work across the full catalog too.
        val wood = matchStationsWildcard("wood", index.stations)
        assertTrue(wood.any { it.name.contains("Hollywood", ignoreCase = true) })
    }
}
