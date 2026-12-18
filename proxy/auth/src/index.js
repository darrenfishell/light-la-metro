/**
 * Auth Worker — issues per-install tokens into shared D1.
 *
 * POST /v1/register  → { install_id, token }  (token shown once)
 * POST /v1/revoke    → operator-only (ADMIN_API_KEY); body { install_id } or { token }
 * GET  /health
 *
 * The query Worker validates the same D1 rows; it does not mint tokens.
 */

const TOKEN_PREFIX = "imt_";
const REGISTER_LIMIT_PER_IP_PER_DAY = 20;

export default {
  async fetch(request, env) {
    try {
      return await handle(request, env);
    } catch (err) {
      const message = err instanceof Error ? err.message : "Internal error";
      return json({ error: message }, 500);
    }
  },
};

async function handle(request, env) {
  if (request.method === "OPTIONS") {
    return new Response(null, { status: 204, headers: corsHeaders() });
  }

  const url = new URL(request.url);
  if (url.pathname === "/health" || url.pathname === "/") {
    return json({ ok: true, service: "la-metro-auth" });
  }

  if (url.pathname === "/v1/register" && request.method === "POST") {
    return register(request, env);
  }

  if (url.pathname === "/v1/revoke" && request.method === "POST") {
    return revoke(request, env);
  }

  return json({ error: "Not found" }, 404);
}

async function register(request, env) {
  await ensureSchema(env.DB);

  const ip = request.headers.get("CF-Connecting-IP") || "unknown";
  const ipHash = await sha256Hex(ip);
  const day = new Date().toISOString().slice(0, 10);

  const recent = await env.DB.prepare(
    `SELECT COUNT(*) AS n FROM installs
     WHERE created_ip_hash = ? AND created_at >= ? AND revoked_at IS NULL`,
  )
    .bind(ipHash, `${day}T00:00:00.000Z`)
    .first();

  if ((recent?.n ?? 0) >= REGISTER_LIMIT_PER_IP_PER_DAY) {
    return json({ error: "Registration rate limit exceeded" }, 429);
  }

  const installId = crypto.randomUUID();
  const token = TOKEN_PREFIX + base64Url(crypto.getRandomValues(new Uint8Array(32)));
  const tokenHash = await sha256Hex(token);
  const now = new Date().toISOString();

  await env.DB.prepare(
    `INSERT INTO installs (id, token_hash, created_at, last_seen_at, created_ip_hash)
     VALUES (?, ?, ?, ?, ?)`,
  )
    .bind(installId, tokenHash, now, now, ipHash)
    .run();

  return json(
    {
      install_id: installId,
      token,
      token_type: "bearer",
      // Hint for the app: store in private prefs; send as Authorization: Bearer <token>
    },
    201,
  );
}

async function revoke(request, env) {
  const admin = env.ADMIN_API_KEY;
  if (!admin || request.headers.get("X-Admin-Key") !== admin) {
    return json({ error: "Unauthorized" }, 401);
  }

  await ensureSchema(env.DB);
  let body;
  try {
    body = await request.json();
  } catch {
    return json({ error: "Expected JSON body" }, 400);
  }

  const now = new Date().toISOString();
  if (body.install_id) {
    const result = await env.DB.prepare(
      `UPDATE installs SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL`,
    )
      .bind(now, body.install_id)
      .run();
    return json({ revoked: (result.meta?.changes ?? 0) > 0, install_id: body.install_id });
  }

  if (body.token) {
    const tokenHash = await sha256Hex(body.token);
    const result = await env.DB.prepare(
      `UPDATE installs SET revoked_at = ? WHERE token_hash = ? AND revoked_at IS NULL`,
    )
      .bind(now, tokenHash)
      .run();
    return json({ revoked: (result.meta?.changes ?? 0) > 0 });
  }

  return json({ error: "Provide install_id or token" }, 400);
}

async function ensureSchema(db) {
  await db
    .prepare(
      `CREATE TABLE IF NOT EXISTS installs (
        id TEXT PRIMARY KEY,
        token_hash TEXT NOT NULL UNIQUE,
        created_at TEXT NOT NULL,
        last_seen_at TEXT,
        revoked_at TEXT,
        created_ip_hash TEXT
      )`,
    )
    .run();
  await db.prepare(`CREATE INDEX IF NOT EXISTS installs_token_hash_idx ON installs (token_hash)`).run();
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
    "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
    "Access-Control-Allow-Headers": "Content-Type, Authorization, X-Admin-Key",
  };
}

async function sha256Hex(value) {
  const data = new TextEncoder().encode(value);
  const digest = await crypto.subtle.digest("SHA-256", data);
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

function base64Url(bytes) {
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}
