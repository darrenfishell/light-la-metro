package io.github.darrenfishell.lametro.proxy

import io.github.darrenfishell.lametro.data.Station
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant

/**
 * Default endpoints point at the deployed Cloudflare Workers proxy.
 * For local Wrangler dev (`adb reverse tcp:8787 tcp:8787` / `8788`), pass custom
 * `http://127.0.0.1:8787` and `http://127.0.0.1:8788` URLs in [ProxyConfig].
 */
data class ProxyConfig(
    val authBaseUrl: String = "https://la-metro-auth.darren-fishell.workers.dev",
    val queryBaseUrl: String = "https://la-metro-query.darren-fishell.workers.dev",
)

@Serializable
data class RegisterResponse(
    @SerialName("install_id") val installId: String,
    val token: String,
)

@Serializable
data class ProxyDeparture(
    @SerialName("route_id") val routeId: String = "",
    val line: String = "",
    @SerialName("direction_id") val directionId: Int? = null,
    @SerialName("stop_id") val stopId: String? = null,
    @SerialName("epoch_seconds") val epochSeconds: Long,
    val live: Boolean = false,
    val cancelled: Boolean = false,
)

@Serializable
data class ProxyDeparturesResponse(
    val source: String = "proxy",
    @SerialName("fetched_at") val fetchedAt: Long = 0L,
    val departures: List<ProxyDeparture> = emptyList(),
)

data class StationLiveSnapshot(
    val fetchedAt: Instant,
    val source: String,
    val departures: List<ProxyDeparture>,
)

class ProxyAuthException(val statusCode: Int, message: String) : Exception(message)

private val proxyJson = Json { ignoreUnknownKeys = true; isLenient = true }

fun parseStationDepartures(body: String, fallbackNow: Instant = Instant.now()): StationLiveSnapshot {
    val parsed = proxyJson.decodeFromString(ProxyDeparturesResponse.serializer(), body)
    val fetched = if (parsed.fetchedAt > 0L) Instant.ofEpochSecond(parsed.fetchedAt) else fallbackNow
    return StationLiveSnapshot(
        fetchedAt = fetched,
        source = parsed.source,
        departures = parsed.departures,
    )
}

class ProxyClient(private val config: ProxyConfig = ProxyConfig()) {
    private val client = HttpClient(OkHttp) {
        install(HttpTimeout) {
            connectTimeoutMillis = 8_000
            requestTimeoutMillis = 12_000
        }
    }

    suspend fun register(): Result<RegisterResponse> = runCatching {
        val response = client.post("${config.authBaseUrl.trimEnd('/')}/v1/register")
        val body = response.bodyAsText()
        if (!response.status.isSuccess()) {
            error("Register HTTP ${response.status.value}: ${body.take(160)}")
        }
        proxyJson.decodeFromString(RegisterResponse.serializer(), body)
    }

    suspend fun stationDepartures(
        token: String,
        station: Station,
        routeIds: Set<String>,
        stopIds: Set<String>,
    ): Result<StationLiveSnapshot> = runCatching {
        val response = client.get("${config.queryBaseUrl.trimEnd('/')}/v1/station-departures") {
            header(HttpHeaders.Authorization, "Bearer $token")
            parameter("lat", station.lat)
            parameter("lon", station.lon)
            if (routeIds.isNotEmpty()) parameter("route_ids", routeIds.joinToString(","))
            if (stopIds.isNotEmpty()) parameter("stop_ids", stopIds.joinToString(","))
        }
        val body = response.bodyAsText()
        if (response.status.value == 401 || response.status.value == 403) {
            throw ProxyAuthException(response.status.value, "Proxy auth HTTP ${response.status.value}")
        }
        if (!response.status.isSuccess()) {
            error("Proxy departures HTTP ${response.status.value}: ${body.take(160)}")
        }
        parseStationDepartures(body)
    }

    fun close() = client.close()
}
