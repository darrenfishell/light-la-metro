-- Install tokens for the LA Metro proxy.
-- Applied once after D1 is created (see proxy/README.md).

CREATE TABLE IF NOT EXISTS installs (
  id TEXT PRIMARY KEY,
  token_hash TEXT NOT NULL UNIQUE,
  created_at TEXT NOT NULL,
  last_seen_at TEXT,
  revoked_at TEXT,
  created_ip_hash TEXT
);

CREATE INDEX IF NOT EXISTS installs_token_hash_idx ON installs (token_hash);
CREATE INDEX IF NOT EXISTS installs_created_at_idx ON installs (created_at);
