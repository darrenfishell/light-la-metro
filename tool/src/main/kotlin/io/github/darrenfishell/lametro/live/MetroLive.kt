package io.github.darrenfishell.lametro.live

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant

private const val REALTIME_BASE = "wss://api.metro.net/ws"
private const val API_BASE = "https://api.metro.net"

/** Collecting stops once the stream wraps around to the first trip again, or after this long. */
private const val SNAPSHOT_MAX_MILLIS = 15_000L
private const val CONNECT_TIMEOUT_MILLIS = 25_000L

@Serializable
data class RtMessage(val id: String? = null, val tripUpdate: RtTripUpdate? = null)

@Serializable
data class RtTripUpdate(
    val trip: RtTrip = RtTrip(),
    val stopTimeUpdate: List<RtStopTime> = emptyList(),
    val timestamp: String? = null,
)

@Serializable
data class RtTrip(
    val tripId: String? = null,
    val routeId: String? = null,
    val directionId: Int? = null,
    val scheduleRelationship: String? = null,
)

@Serializable
data class RtStopTime(
    val stopId: String? = null,
    val arrival: RtTime? = null,
    val departure: RtTime? = null,
    val scheduleRelationship: String? = null,
)

@Serializable
data class RtTime(val time: String? = null)

/** One pass over the rail trip-updates stream, keyed by message id. */
data class TripSnapshot(val fetchedAt: Instant, val trips: List<RtTripUpdate>)

data class CanceledSummary(val fetchedAt: Instant, val byLine: Map<String, Int>, val total: Int, val lastUpdated: String?)

class MetroLive {
    private val client = HttpClient(OkHttp) {
        install(WebSockets)
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            requestTimeoutMillis = 20_000
        }
    }

    suspend fun railTripUpdates(): Result<TripSnapshot> = runCatching {
        val seen = LinkedHashMap<String, RtTripUpdate>()
        val completed = withTimeoutOrNull(CONNECT_TIMEOUT_MILLIS) {
            client.webSocket("$REALTIME_BASE/LACMTA_Rail/trip_updates") {
                var firstId: String? = null
                var startedAt = 0L
                for (frame in incoming) {
                    if (frame !is Frame.Text) continue
                    val message = parseTripMessage(frame.readText()) ?: continue
                    val id = message.id ?: continue
                    val update = message.tripUpdate ?: continue
                    if (firstId == null) {
                        firstId = id
                        startedAt = System.currentTimeMillis()
                    } else if (id == firstId) {
                        break
                    }
                    seen[id] = update
                    if (System.currentTimeMillis() - startedAt > SNAPSHOT_MAX_MILLIS) break
                }
            }
            true
        }
        if (completed == null && seen.isEmpty()) error("No realtime data received")
        TripSnapshot(Instant.now(), seen.values.toList())
    }

    suspend fun canceledSummary(): Result<CanceledSummary> = runCatching {
        val response = client.get("$API_BASE/canceled_service_summary")
        if (!response.status.isSuccess()) error("Canceled service HTTP ${response.status.value}")
        parseCanceledSummary(response.bodyAsText(), Instant.now())
    }

    fun close() = client.close()
}

private val json = Json { ignoreUnknownKeys = true; isLenient = true }

fun parseTripMessage(text: String): RtMessage? {
    if (!text.trimStart().startsWith("{")) return null
    return runCatching { json.decodeFromString(RtMessage.serializer(), text) }.getOrNull()
}

fun parseCanceledSummary(text: String, fetchedAt: Instant): CanceledSummary {
    val root = json.parseToJsonElement(text).jsonObject
    val summary = root["canceled_trips_summary"]?.jsonObject.orEmpty()
    val byLine = summary.mapNotNull { (line, count) -> count.jsonPrimitive.intOrNull?.let { line to it } }.toMap()
    val total = root["total_canceled_trips"]?.jsonPrimitive?.int ?: byLine.values.sum()
    val updated = root["last_updated"]?.jsonPrimitive?.content
    return CanceledSummary(fetchedAt, byLine, total, updated)
}

fun RtStopTime.epochSeconds(): Long? = (arrival?.time ?: departure?.time)?.toLongOrNull()
