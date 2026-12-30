/**
 * Query Worker — validates per-install Bearer tokens against shared D1, then
 * serves live departures from the Swiftly snapshot stored in D1.
 *
 * Phones never call Swiftly. Only the one-minute Cron Trigger refreshes the
 * full lametro-rail trip-updates feed. GET /v1/station-departures reads that
 * snapshot from isolate memory or D1 and filters it.
 *
 * GET /health
 * GET /v1/station-departures?lat=…&lon=…&route_ids=…&stop_ids=…  (Bearer)
 * GET /v1/departures?stop_ids=…                                  (Bearer)
 */

import { filterDepartures, normalizeTripUpdateFeeds } from "./swiftly.js";

const SWIFTLY_BASE = "https://api.goswift.ly/real-time";
const SWIFTLY_AGENCIES = ["lametro-rail"];
const QUERY_LIMIT_PER_TOKEN_PER_DAY = 200;
const CRON_INTERVAL_MS = 60_000;
/** Serve a snapshot across a missed cron tick, then require a fresh cron fill. */
const SNAPSHOT_MAX_AGE_MS = 180_000;
const SNAPSHOT_ROW_ID = 1;

/** Per-isolate snapshot so repeat station opens do not re-parse D1 JSON. */
let memorySnapshot = null;
let refreshInFlight = null;

export default {
  async fetch(request, env, ctx) {
    try {
      return await handle(request, env, ctx);
    } catch (err) {
      const message = err instanceof Error ? err.message : "Internal error";
      return json({ error: message }, 500);
    }
  },

  async scheduled(_event, env, ctx) {
    ctx.waitUntil(refreshSnapshot(env));
  },
};

async function handle(request, env, ctx) {
  if (request.method === "OPTIONS") {
    return new Response(null, { status: 204, headers: corsHeaders() });
  }

  const url = new URL(request.url);
  if (url.pathname === "/health" || url.pathname === "/") {
    return json({
      ok: true,
      service: "la-metro-query",
      upstream: "swiftly",
      refresh: "cron",
      cron_seconds: CRON_INTERVAL_MS / 1000,
      snapshot_max_age_seconds: SNAPSHOT_MAX_AGE_MS / 1000,
    });
  }

  if (url.pathname === "/v1/station-departures" && request.method === "GET") {
    return stationDepartures(request, url, env, ctx);
  }

  if (url.pathname === "/v1/departures" && request.method === "GET") {
    return stopDepartures(request, url, env, ctx);
  }

  return json({ error: "Not found" }, 404);
}

/**
 * Provider-agnostic station departures endpoint used by the Light Phone tool.
 * Reads the cached full-system snapshot. Phone traffic never calls Swiftly.
 */
async function stationDepartures(request, url, env, ctx) {
  const install = await requireInstall(request, env);
  if (install instanceof Response) return install;

  const lat = Number(url.searchParams.get("lat"));
  const lon = Number(url.searchParams.get("lon"));
  if (!Number.isFinite(lat) || !Number.isFinite(lon)) {
    return json({ error: "Missing or invalid lat/lon query parameters" }, 400);
  }

  return serveFilteredSnapshot(request, url, env, ctx, install);
}

async function stopDepartures(request, url, env, ctx) {
  const install = await requireInstall(request, env);
  if (install instanceof Response) return install;
  return serveFilteredSnapshot(request, url, env, ctx, install);
}

async function serveFilteredSnapshot(request, url, env, ctx, install) {
  const day = new Date().toISOString().slice(0, 10);
  const allowed = await consumeDailyQuota(env.DB, install.id, day, QUERY_LIMIT_PER_TOKEN_PER_DAY);
  if (!allowed) {
    return json({ error: "Daily query limit exceeded for this install" }, 429);
  }

  const snapshotResult = await getSnapshot(env);
  if (snapshotResult instanceof Response) return snapshotResult;

  const routeFilter = parseCsv(url.searchParams.get("route_ids"));
  const stopFilter = parseCsv(
    url.searchParams.get("stop_ids") || url.searchParams.get("global_stop_ids"),
  );
  const payload = filterDepartures(snapshotResult.snapshot, routeFilter, stopFilter);

  const nowIso = new Date().toISOString();
  ctx.waitUntil(
    env.DB.prepare(`UPDATE installs SET last_seen_at = ? WHERE id = ?`).bind(nowIso, install.id).run(),
  );

  return json(payload, 200, {
    "X-Proxy-Cache": snapshotResult.cache,
    "X-Snapshot-Age-Ms": String(snapshotResult.ageMs),
  });
}

async function getSnapshot(env) {
  const nowMs = Date.now();
  if (memorySnapshot && nowMs - memorySnapshot.storedAt < SNAPSHOT_MAX_AGE_MS) {
    return {
      snapshot: memorySnapshot.snapshot,
      cache: "HIT",
      ageMs: nowMs - memorySnapshot.storedAt,
    };
  }

  const cached = await readCachedSnapshot(env.DB);
  if (cached && nowMs - cached.storedAt < SNAPSHOT_MAX_AGE_MS) {
    memorySnapshot = cached;
    return {
      snapshot: cached.snapshot,
      cache: "HIT",
      ageMs: nowMs - cached.storedAt,
    };
  }

  return json({ error: "Live snapshot is not ready" }, 503);
}

async function refreshSnapshot(env) {
  if (refreshInFlight) return refreshInFlight;

  refreshInFlight = (async () => {
    const key = env.SWIFTLY_API_KEY;
    if (!key) {
      throw new Error(
        "SWIFTLY_API_KEY is not configured. Set via wrangler secret put on the query Worker.",
      );
    }

    const feeds = await Promise.all(
      SWIFTLY_AGENCIES.map((agency) => fetchAgencyFeed(agency, key)),
    );
    const storedAt = Date.now();
    const snapshot = normalizeTripUpdateFeeds(feeds, Math.floor(storedAt / 1000));
    const record = { storedAt, snapshot };
    memorySnapshot = record;
    await writeCachedSnapshot(env.DB, record);
    return record;
  })();

  try {
    return await refreshInFlight;
  } finally {
    refreshInFlight = null;
  }
}

async function fetchAgencyFeed(agency, key) {
  const upstream = new URL(`${SWIFTLY_BASE}/${agency}/gtfs-rt-trip-updates`);
  upstream.searchParams.set("format", "json");
  const response = await fetch(upstream.toString(), {
    headers: {
      Authorization: key,
      Accept: "application/json",
    },
  });
  if (!response.ok) {
    const detail = (await response.text()).slice(0, 200);
    throw new Error(`Swiftly ${agency} returned HTTP ${response.status}${detail ? `: ${detail}` : ""}`);
  }
  return response.json();
}

async function ensureSnapshotTable(db) {
  await db
    .prepare(
      `CREATE TABLE IF NOT EXISTS swiftly_snapshot (
        id INTEGER PRIMARY KEY CHECK (id = 1),
        stored_at INTEGER NOT NULL,
        payload TEXT NOT NULL
      )`,
    )
    .run();
}

async function readCachedSnapshot(db) {
  try {
    await ensureSnapshotTable(db);
    const row = await db
      .prepare(`SELECT stored_at, payload FROM swiftly_snapshot WHERE id = ?`)
      .bind(SNAPSHOT_ROW_ID)
      .first();
    if (!row?.payload || typeof row.stored_at !== "number") return null;
    const snapshot = JSON.parse(row.payload);
    if (!snapshot?.departures) return null;
    return { storedAt: row.stored_at, snapshot };
  } catch {
    return null;
  }
}

async function writeCachedSnapshot(db, record) {
  await ensureSnapshotTable(db);
  await db
    .prepare(
      `INSERT INTO swiftly_snapshot (id, stored_at, payload) VALUES (?, ?, ?)
       ON CONFLICT(id) DO UPDATE SET stored_at = excluded.stored_at, payload = excluded.payload`,
    )
    .bind(SNAPSHOT_ROW_ID, record.storedAt, JSON.stringify(record.snapshot))
    .run();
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
