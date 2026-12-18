/**
 * Query Worker — validates per-install Bearer tokens against shared D1, then
 * proxies Transit App departures. Does not mint tokens (see auth Worker).
 *
 * GET /health
 * GET /v1/departures?global_stop_ids=…   (Authorization: Bearer <token>)
 */

const TRANSIT_BASE = "https://external.transitapp.com";
const QUERY_LIMIT_PER_TOKEN_PER_DAY = 200;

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

  if (url.pathname === "/v1/departures" && request.method === "GET") {
    return departures(request, url, env, ctx);
  }

  return json({ error: "Not found" }, 404);
}

async function departures(request, url, env, ctx) {
  const install = await requireInstall(request, env);
  if (install instanceof Response) return install;

  const day = new Date().toISOString().slice(0, 10);
  // Soft quota: count successful auth'd calls today via last_seen day buckets would need
  // a separate counters table; for v1 use a simple daily counter row keyed by install.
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

function json(data, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "Content-Type": "application/json", ...corsHeaders() },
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
