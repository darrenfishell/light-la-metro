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

    /**
     * Stations from [stationId] toward the bottom of this layout (inclusive).
     * Used after a station search so flip still reads the other way from that point.
     */
    fun startingAt(stationId: String?): LineLayout {
        if (stationId == null) return this
        val start = stations.indexOfFirst { it.id == stationId }
        if (start <= 0) return this
        val rest = stations.drop(start)
        val newSections = mutableListOf<AxisSection>()
        sections.forEachIndexed { si, section ->
            val pivot = pivotIndex(si)
            val lastOwned = pivot ?: stations.lastIndex
            if (start > lastOwned) return@forEachIndexed
            // A shared bend station belongs to the next stretch as its top end.
            if (pivot != null && start == pivot && si < sections.lastIndex) return@forEachIndexed
            val endsAt = section.endsAt?.takeIf { name ->
                stations.indexOfFirst { it.name == name } > start
            }
            newSections += AxisSection(section.top, section.bottom, endsAt)
        }
        val cleaned = when {
            newSections.isEmpty() -> listOf(sections.last().copy(endsAt = null))
            else -> newSections.mapIndexed { i, s ->
                if (i == newSections.lastIndex) s.copy(endsAt = null) else s
            }
        }
        return LineLayout(rest, cleaned)
    }
}

/**
 * Stations on [stations] matching [query] as whitespace-separated wildcards.
 *
 * Each token must match the name as a substring (so `wood` hits Hollywood). Optional `*` / `?`
 * glob characters are supported (`*wood*`, `7th*`, `van?nuys` after stripping separators).
 * Ranked starts-with, then word-prefix, then contains.
 */
fun matchStationsWildcard(query: String, stations: List<Station>): List<Station> {
    val tokens = query.trim().lowercase().split(Regex("\\s+")).mapNotNull { raw ->
        val t = raw.trim()
        if (t.isEmpty() || t.all { it == '*' || it == '?' }) null else t
    }
    if (tokens.isEmpty()) return stations
    return stations.mapNotNull { station ->
        val name = station.name.lowercase()
        if (tokens.any { !tokenMatchesStationName(it, name) }) return@mapNotNull null
        val first = tokens.first().trim('*', '?')
        val rank = when {
            first.isEmpty() -> 2
            name.startsWith(first) -> 0
            name.split(Regex("[^a-z0-9]+")).any { it.startsWith(first) } -> 1
            else -> 2
        }
        rank to station
    }.sortedWith(compareBy({ it.first }, { it.second.name })).map { it.second }
}

/** Substring match, or glob when the token contains `*` / `?` (matched anywhere in the name). */
internal fun tokenMatchesStationName(token: String, nameLower: String): Boolean {
    if ('*' !in token && '?' !in token) return token in nameLower
    val pattern = buildString {
        append(".*")
        token.forEach { ch ->
            when (ch) {
                '*' -> append(".*")
                '?' -> append('.')
                else -> append(Regex.escape(ch.toString()))
            }
        }
        append(".*")
    }
    return Regex(pattern).containsMatchIn(nameLower)
}

/** Best station on [stations] for a typed [query], or null if nothing matches. */
fun matchStationQuery(query: String, stations: List<Station>): Station? =
    matchStationsWildcard(query, stations).firstOrNull()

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
