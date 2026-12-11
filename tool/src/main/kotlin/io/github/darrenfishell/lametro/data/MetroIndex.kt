package io.github.darrenfishell.lametro.data

import kotlinx.serialization.json.Json
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class MetroIndex(val data: MetroData) {
    val lines: List<Line> = data.lines
    val stations: List<Station> = data.stations

    private val linesById = lines.associateBy { it.id }
    private val stationsById = stations.associateBy { it.id }
    private val stationByStopId: Map<String, Station> = buildMap {
        for (station in stations) {
            for (platform in station.platforms) {
                for (stopId in platform.stopIds) put(stopId, station)
            }
        }
    }

    fun line(id: String): Line? = linesById[id]
    fun station(id: String): Station? = stationsById[id]
    fun stationForStop(stopId: String): Station? = stationByStopId[stopId]
    fun stationName(id: String): String = stationsById[id]?.name ?: id

    fun lineForRoute(routeId: String): Line? = lines.firstOrNull { it.routeId == routeId }

    /** Stations ordered along the line's longest direction, without minor street stops. */
    fun stationsOnLine(lineId: String): List<Station> {
        val line = linesById[lineId] ?: return emptyList()
        val order = line.directions.maxByOrNull { it.stations.size }?.stations ?: return emptyList()
        return order.mapNotNull { stationsById[it] }.filterNot { it.minor }.distinctBy { it.id }
    }

    fun nearest(lat: Double, lon: Double, count: Int = 1, includeMinor: Boolean = false): List<Pair<Station, Double>> =
        stations.asSequence()
            .filter { includeMinor || !it.minor }
            .map { it to distanceMeters(lat, lon, it.lat, it.lon) }
            .sortedBy { it.second }
            .take(count)
            .toList()

    fun transfersFrom(station: Station, platform: Platform): List<TransferHint> =
        station.platforms.filter { it.id != platform.id }.map { other ->
            val step = if (platform.level != null && other.level != null) {
                other.level.compareTo(platform.level)
            } else {
                null
            }
            TransferHint(lines = other.lines, levelStep = step, label = other.label)
        }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(bytes: ByteArray): MetroIndex =
            MetroIndex(json.decodeFromString(MetroData.serializer(), bytes.decodeToString()))
    }
}

/** [levelStep] is +1 when the other platform is above, -1 below, 0 on the same level, null when unknown. */
data class TransferHint(val lines: List<String>, val levelStep: Int?, val label: String?)

fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6_371_000.0
    val p1 = lat1 * PI / 180
    val p2 = lat2 * PI / 180
    val dp = (lat2 - lat1) * PI / 180
    val dl = (lon2 - lon1) * PI / 180
    val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
    return 2 * r * atan2(sqrt(a), sqrt(1 - a))
}

fun formatDistance(meters: Double): String = when {
    meters < 950 -> "${(meters / 50).toInt().coerceAtLeast(1) * 50} m"
    meters < 20_000 -> "%.1f km".format(meters / 1000)
    else -> "${(meters / 1000).toInt()} km"
}
