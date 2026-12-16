package io.github.darrenfishell.lametro.data

import kotlinx.serialization.Serializable

/** Shape of `assets/metro.json`, written by `scripts/metro_data/build.py`. */
@Serializable
data class MetroData(
    val generatedAt: String,
    val feeds: Map<String, FeedRange> = emptyMap(),
    val serviceDates: Map<String, Map<String, String>> = emptyMap(),
    val lines: List<Line>,
    val stations: List<Station>,
    val basemap: Basemap,
    val landmarks: List<Landmark> = emptyList(),
)

@Serializable
data class FeedRange(val start: String? = null, val end: String? = null)

@Serializable
data class Line(
    val id: String,
    val name: String,
    val mode: String,
    val kind: String,
    val agency: String,
    val routeId: String,
    val color: String,
    val directions: List<LineDirection>,
    val geo: List<List<Double>> = emptyList(),
    val schematicStations: List<String> = emptyList(),
) {
    val isBusway: Boolean get() = mode == "busway"
    val isSubway: Boolean get() = kind == "subway"
}

@Serializable
data class LineDirection(val dir: Int, val terminus: String, val stations: List<String>)

@Serializable
data class Station(
    val id: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val lines: List<String>,
    val minor: Boolean = false,
    val levelsVerified: Boolean? = null,
    val transferNote: String? = null,
    val platforms: List<Platform>,
    val sx: Double? = null,
    val sy: Double? = null,
)

@Serializable
data class Platform(
    val id: String,
    val lines: List<String>,
    val mode: String,
    val label: String? = null,
    val level: Int? = null,
    val stopIds: List<String>,
    val tracks: List<Track>,
)

@Serializable
data class Track(val split: Boolean, val services: List<Service>)

@Serializable
data class Service(
    val line: String,
    val dir: Int,
    val next: String,
    val terminus: String,
    val stopId: String,
    /** Day type ("Weekday", "Saturday", "Sunday") to minutes after service-day midnight; may exceed 1440. */
    val schedule: Map<String, List<Int>> = emptyMap(),
)

@Serializable
data class Basemap(
    val bbox: List<Double>,
    val coast: List<List<List<Double>>> = emptyList(),
    val roads: List<Road> = emptyList(),
)

/**
 * [kind] is freeway or arterial — geographic map draws arterials once zoomed in.
 * Older assets without [kind] are treated as freeways.
 */
@Serializable
data class Road(val label: String? = null, val points: List<List<Double>>, val kind: String = "freeway")

/**
 * Stable place types for the geographic map. [kind] drives which zoom level shows the label
 * (a few overview anchors at fit; airport/stadium/university after zoom-in; park/shopping deep).
 */
@Serializable
data class Landmark(
    val name: String,
    val lat: Double,
    val lon: Double,
    val nearStation: String? = null,
    val kind: String = "landmark",
)
