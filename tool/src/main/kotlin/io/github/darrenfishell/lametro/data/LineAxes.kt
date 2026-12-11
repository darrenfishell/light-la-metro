package io.github.darrenfishell.lametro.data

enum class Compass(val label: String) { North("NORTH"), South("SOUTH"), East("EAST"), West("WEST") }

/**
 * One stretch of a line that runs along a single compass axis. [top] is the compass direction of the
 * top of the list within this stretch and [bottom] the opposite. A stretch runs until [endsAt] (a
 * station name shared with the next stretch), or to the end of the line when null.
 */
data class AxisSection(val top: Compass, val bottom: Compass, val endsAt: String? = null)

/** A line laid out top to bottom, with the compass label to show at the top and bottom of each stretch. */
data class LineLayout(val stations: List<Station>, val sections: List<AxisSection>) {
    /** Index of the station where section [i] ends and section i + 1 begins; null for the last section. */
    fun pivotIndex(i: Int): Int? {
        val name = sections[i].endsAt ?: return null
        return stations.indexOfFirst { it.name == name }.takeIf { it >= 0 }
    }

    /** Same line read the other way: stations reversed, compass captions swapped. */
    fun flipped(): LineLayout {
        val pivots = sections.mapNotNull { it.endsAt }.asReversed()
        val newSections = sections.asReversed().mapIndexed { i, section ->
            AxisSection(
                top = section.bottom,
                bottom = section.top,
                endsAt = if (i == sections.lastIndex) null else pivots.getOrNull(i),
            )
        }
        return LineLayout(stations.reversed(), newSections)
    }
}

/**
 * Hand-maintained compass orientation per line. Lists always put the north or east end on top.
 * Metro's GTFS has no direction names, so these follow the map; the A Line bends at Union.
 */
private data class AxisSpec(val topTerminus: String, val sections: List<AxisSection>)

private val EAST_WEST = listOf(AxisSection(Compass.East, Compass.West))
private val NORTH_SOUTH = listOf(AxisSection(Compass.North, Compass.South))

private val AXES: Map<String, AxisSpec> = mapOf(
    "A" to AxisSpec(
        topTerminus = "Pomona North",
        sections = listOf(
            AxisSection(Compass.East, Compass.West, endsAt = "Union"),
            AxisSection(Compass.North, Compass.South),
        ),
    ),
    "B" to AxisSpec("North Hollywood", NORTH_SOUTH),
    "C" to AxisSpec("Norwalk", EAST_WEST),
    "D" to AxisSpec("Union", EAST_WEST),
    "E" to AxisSpec("Atlantic", EAST_WEST),
    "K" to AxisSpec("Expo / Crenshaw", NORTH_SOUTH),
    "G" to AxisSpec("North Hollywood", EAST_WEST),
    "J" to AxisSpec("El Monte", NORTH_SOUTH),
)

fun MetroIndex.lineLayout(lineId: String): LineLayout {
    val stations = stationsOnLine(lineId)
    val spec = AXES[lineId] ?: return LineLayout(stations, NORTH_SOUTH)
    val flipped = stations.lastOrNull()?.name == spec.topTerminus
    return LineLayout(if (flipped) stations.reversed() else stations, spec.sections)
}
