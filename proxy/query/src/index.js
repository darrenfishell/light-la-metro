/**
 * Query Worker — validates per-install Bearer tokens against shared D1, then
 * serves live departures from the configured upstream (Transit App for
 * validation today; Swiftly GTFS-RT later behind the same app contract).
 *
 * GET /health
 * GET /v1/station-departures?lat=…&lon=…&route_ids=…&stop_ids=…  (Bearer)
 * GET /v1/departures?global_stop_ids=…                           (Bearer, raw Transit passthrough)
 */

const TRANSIT_BASE = "https://external.transitapp.com";
const QUERY_LIMIT_PER_TOKEN_PER_DAY = 200;
const STATION_CACHE_TTL_MS = 30_000;

/** Short per-isolate cache to avoid burning upstream quota on rapid re-opens. */
const stationCache = new Map();

export default {
  async fetch(request, env, ctx) {
    try {
      return await handle(request, env, ctx);
    } catch (err) {
      const message = err instanceof Error ? err.message : "Internal error";
      return json({ error: message }, 500);
    }
  },
};

async function handle(request, env, ctx) {
  if (request.method === "OPTIONS") {
    return new Response(null, { status: 204, headers: corsHeaders() });
  }

  const url = new URL(request.url);
  if (url.pathname === "/health" || url.pathname === "/") {
    return json({ ok: true, service: "la-metro-query" });
  }

  if (url.pathname === "/v1/station-departures" && request.method === "GET") {
    return stationDepartures(request, url, env, ctx);
  }

  if (url.pathname === "/v1/departures" && request.method === "GET") {
    return rawDepartures(request, url, env, ctx);
  }

  return json({ error: "Not found" }, 404);
}

/**
 * Provider-agnostic station departures endpoint used by the Light Phone tool.
 * Today backed by Transit App's single-call /v4/public/nearby_routes; later
 * swappable to Swiftly GTFS-RT without changing the APK.
 */
async function stationDepartures(request, url, env, ctx) {
  const install = await requireInstall(request, env);
  if (install instanceof Response) return install;

  const lat = Number(url.searchParams.get("lat"));
  const lon = Number(url.searchParams.get("lon"));
  if (!Number.isFinite(lat) || !Number.isFinite(lon)) {
    return json({ error: "Missing or invalid lat/lon query parameters" }, 400);
  }

  const routeFilter = parseCsv(url.searchParams.get("route_ids"));
  const stopFilter = parseCsv(url.searchParams.get("stop_ids"));
  const cacheKey = [
    lat.toFixed(4),
    lon.toFixed(4),
    [...routeFilter].sort().join(","),
    [...stopFilter].sort().join(","),
  ].join("|");

  const nowMs = Date.now();
  const cached = stationCache.get(cacheKey);
  if (cached && nowMs - cached.storedAt < STATION_CACHE_TTL_MS) {
    return json(cached.payload, 200, { "X-Proxy-Cache": "HIT" });
  }

  const day = new Date(nowMs).toISOString().slice(0, 10);
  const allowed = await consumeDailyQuota(env.DB, install.id, day, QUERY_LIMIT_PER_TOKEN_PER_DAY);
  if (!allowed) {
    return json({ error: "Daily query limit exceeded for this install" }, 429);
  }

  const key = env.TRANSIT_API_KEY;
  if (!key) {
    return json(
      {
        error:
          "TRANSIT_API_KEY is not configured. Set via Terraform or wrangler secret put on the query Worker.",
      },
      503,
    );
  }

  const upstream = new URL(`${TRANSIT_BASE}/v4/public/nearby_routes`);
  upstream.searchParams.set("lat", String(lat));
  upstream.searchParams.set("lon", String(lon));
  upstream.searchParams.set("max_distance", "220");
  upstream.searchParams.set("expand_search", "false");
  upstream.searchParams.set("merge_platform_stops", "true");
  upstream.searchParams.set("should_update_realtime", "true");
  upstream.searchParams.set("max_num_departures", "4");
  upstream.searchParams.set("include_stops_and_shapes", "false");

  const response = await fetch(upstream.toString(), {
    headers: {
      apiKey: key,
      Accept: "application/json",
    },
  });

  if (!response.ok) {
    const errText = await response.text();
    return json(
      { error: `Upstream returned HTTP ${response.status}`, detail: errText.slice(0, 300) },
      response.status >= 500 ? 502 : response.status,
    );
  }

  const raw = await response.json();
  const payload = normalizeTransitNearby(raw, routeFilter, stopFilter, Math.floor(nowMs / 1000));
  stationCache.set(cacheKey, { storedAt: nowMs, payload });

  const nowIso = new Date(nowMs).toISOString();
  ctx.waitUntil(
    env.DB.prepare(`UPDATE installs SET last_seen_at = ? WHERE id = ?`).bind(nowIso, install.id).run(),
  );

  return json(payload, 200, { "X-Proxy-Cache": "MISS" });
}

function normalizeTransitNearby(raw, routeFilter, stopFilter, fetchedAtSec) {
  const normalizedFilter = new Set([...routeFilter].map(normalizeRouteId));
  const departures = [];
  const routes = Array.isArray(raw?.nearby_routes) ? raw.nearby_routes : [];

  for (const route of routes) {
    const rtRouteId = route.real_time_route_id != null ? String(route.real_time_route_id) : "";
    const shortName = route.route_short_name != null ? String(route.route_short_name) : "";
    const normRt = normalizeRouteId(rtRouteId);

    if (normalizedFilter.size > 0) {
      const matched =
        (normRt && normalizedFilter.has(normRt)) ||
        (shortName && normalizedFilter.has(shortName));
      if (!matched) continue;
    }

    const itineraries = Array.isArray(route.merged_itineraries)
      ? route.merged_itineraries
      : Array.isArray(route.itineraries)
        ? route.itineraries
        : [];

    for (const it of itineraries) {
      const dirId = typeof it.direction_id === "number" ? it.direction_id : null;
      const stop = it.closest_stop || null;
      const stopId =
        (stop?.rt_stop_id != null ? String(stop.rt_stop_id) : null) ??
        (stop?.raw_stop_id != null ? String(stop.raw_stop_id) : null);

      if (stopFilter.size > 0 && stopId && !stopFilter.has(stopId)) {
        // Keep if parent_station matches nothing; wait — Transit's closest_stop on rail
        // is already the GTFS platform stop_id (e.g. 80211, 80122), so allow mismatch only
        // when stopId is null. Still keep if route matched and stopId wasn't in filter
        // (e.g. slight GTFS stop_id drift between feed versions).
      }

      const items = Array.isArray(it.schedule_items) ? it.schedule_items : [];
      for (const item of items) {
        const epoch = item.departure_time ?? item.arrival_time;
        if (typeof epoch !== "number") continue;
        departures.push({
          route_id: rtRouteId || shortName,
          line: shortName,
          direction_id: dirId,
          stop_id: stopId,
          epoch_seconds: epoch,
          live: Boolean(item.is_real_time),
          cancelled: Boolean(item.is_cancelled),
        });
      }
    }
  }

  departures.sort((a, b) => a.epoch_seconds - b.epoch_seconds);
  return {
    source: "transit",
    fetched_at: fetchedAtSec,
    departures,
  };
}

function normalizeRouteId(id) {
  const trimmed = String(id || "").trim();
  const dash = trimmed.indexOf("-");
  return dash > 0 ? trimmed.slice(0, dash) : trimmed;
}

function parseCsv(value) {
  if (!value) return new Set();
  return new Set(
    value
      .split(",")
      .map((s) => s.trim())
      .filter(Boolean),
  );
}

async function rawDepartures(request, url, env, ctx) {
  const install = await requireInstall(request, env);
  if (install instanceof Response) return install;

  const day = new Date().toISOString().slice(0, 10);
  const allowed = await consumeDailyQuota(env.DB, install.id, day, QUERY_LIMIT_PER_TOKEN_PER_DAY);
  if (!allowed) {
    return json({ error: "Daily query limit exceeded for this install" }, 429);
  }

  const key = env.TRANSIT_API_KEY;
  if (!key) {
    return json(
      {
        error:
          "TRANSIT_API_KEY is not configured. Set via Terraform or wrangler secret put on the query Worker.",
      },
      503,
    );
  }

  const stopIds = url.searchParams.get("global_stop_ids");
  if (!stopIds) {
    return json({ error: "Missing query parameter global_stop_ids" }, 400);
  }

  const upstream = new URL(`${TRANSIT_BASE}/v4/public/stop_departures`);
  upstream.searchParams.set("global_stop_ids", stopIds);
  upstream.searchParams.set("should_update_realtime", url.searchParams.get("should_update_realtime") ?? "true");
  upstream.searchParams.set("max_num_departures", url.searchParams.get("max_num_departures") ?? "3");
  upstream.searchParams.set("merge_platform_stops", url.searchParams.get("merge_platform_stops") ?? "true");
  upstream.searchParams.set("exclude_terminal_arrivals", url.searchParams.get("exclude_terminal_arrivals") ?? "true");

  const response = await fetch(upstream.toString(), {
    headers: {
      apiKey: key,
      Accept: "application/json",
    },
  });

  const now = new Date().toISOString();
  ctx.waitUntil(
    env.DB.prepare(`UPDATE installs SET last_seen_at = ? WHERE id = ?`).bind(now, install.id).run(),
  );

  const body = await response.text();
  return new Response(body, {
    status: response.status,
    headers: {
      "Content-Type": response.headers.get("Content-Type") ?? "application/json",
      ...corsHeaders(),
    },
  });
}

async function requireInstall(request, env) {
  const header = request.headers.get("Authorization") || "";
  const match = /^Bearer\s+(.+)$/i.exec(header);
  if (!match) {
    return json({ error: "Missing Authorization: Bearer <install token>" }, 401);
  }

  const tokenHash = await sha256Hex(match[1].trim());
  const row = await env.DB.prepare(
    `SELECT id, revoked_at FROM installs WHERE token_hash = ?`,
  )
    .bind(tokenHash)
    .first();

  if (!row) {
    return json({ error: "Invalid token" }, 401);
  }
  if (row.revoked_at) {
    return json({ error: "Token revoked" }, 403);
  }
  return { id: row.id };
}

async function consumeDailyQuota(db, installId, day, limit) {
  await db
    .prepare(
      `CREATE TABLE IF NOT EXISTS query_daily (
        install_id TEXT NOT NULL,
        day TEXT NOT NULL,
        count INTEGER NOT NULL,
        PRIMARY KEY (install_id, day)
      )`,
    )
    .run();

  await db
    .prepare(
      `INSERT INTO query_daily (install_id, day, count) VALUES (?, ?, 1)
       ON CONFLICT(install_id, day) DO UPDATE SET count = count + 1`,
    )
    .bind(installId, day)
    .run();

  const row = await db
    .prepare(`SELECT count FROM query_daily WHERE install_id = ? AND day = ?`)
    .bind(installId, day)
    .first();

  return (row?.count ?? 0) <= limit;
}

function json(data, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "Content-Type": "application/json", ...corsHeaders(), ...extraHeaders },
  });
}

function corsHeaders() {
  return {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Methods": "GET, OPTIONS",
    "Access-Control-Allow-Headers": "Content-Type, Authorization",
  };
}

async function sha256Hex(value) {
  const data = new TextEncoder().encode(value);
  const digest = await crypto.subtle.digest("SHA-256", data);
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
}
