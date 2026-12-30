# LA Metro light proxy

Two Cloudflare Workers + one shared **D1** database. Per-install tokens are
minted automatically — you do **not** maintain a hand allowlist after Tool
Library installs.

```
Phone
  │  POST /v1/register  (once)
  ▼
┌─────────────────┐         ┌──────────────────┐
│  Auth Worker    │──write──►│  D1: installs    │
│  la-metro-auth  │         │  (token hashes)  │
└─────────────────┘         └────────▲─────────┘
                                     │ read
Phone                                │
  │  GET /v1/station-departures      │
  │  Authorization: Bearer <token>   │
  ▼                                  │
┌─────────────────┐   1 min cron     │
│  Query Worker   │──────────────────┘
│  la-metro-query │──Authorization──► Swiftly GTFS-RT
└─────────────────┘   lametro-rail
```

| Service | URL role | Secrets |
| --- | --- | --- |
| **Auth** | Issues `imt_…` tokens into D1 | Optional `ADMIN_API_KEY` (revoke) |
| **Query** | Validates Bearer → serves cached Swiftly snapshot | `SWIFTLY_API_KEY` |
| **D1** | Shared store of **hashes** only (plaintext token never stored) | — |

Provisioning: Terraform in [`infrastructure/cloudflare/`](../infrastructure/cloudflare/).

The phone never talks to Swiftly. A one-minute Cron Trigger on `la-metro-query`
downloads the full-system
[`gtfs-rt-trip-updates`](https://docs.goswift.ly/docs/realtime-standalone/613d1d7f1eae3-gtfs-rt-trip-updates)
feed for `lametro-rail` and stores a normalized snapshot in D1. Station
requests only read that global snapshot and never call Swiftly.
Cloudflare cron cannot fire faster than once per minute. Bus and busway
traffic is not requested.

---

## Why two Workers?

- **Separation of duties:** minting credentials vs calling Swiftly with the Metro GTFS-RT key.
- **Independent deploy/rate limits:** registration spam does not share the same surface as departures.
- **Same D1 binding** on both — the “allowlist” is rows the auth Worker inserts; the query Worker only `SELECT`s.

You never assign tokens from a console after install. The app calls register once, stores the token in private prefs, and sends it on every departures request.

---

## API

### Auth — `POST /v1/register`

```bash
curl -sS -X POST "$AUTH_URL/v1/register"
# → { "install_id": "…", "token": "imt_…", "token_type": "bearer" }
```

- Rate-limited per client IP (default 20/day).
- Store `token` on device; treat like a password.

### Auth — `POST /v1/revoke` (operator)

```bash
curl -sS -X POST "$AUTH_URL/v1/revoke" \
  -H "X-Admin-Key: $ADMIN_API_KEY" \
  -H "Content-Type: application/json" \
  -d '{"install_id":"…"}'
```

### Query — `GET /v1/station-departures`

```bash
curl -sS -H "Authorization: Bearer $TOKEN" \
  "$QUERY_URL/v1/station-departures?lat=34.0486&lon=-118.2587&route_ids=802&stop_ids=80211"
```

- Rejects missing / unknown / revoked tokens.
- Soft cap per install per UTC day (default 200).
- Returns `{ source, fetched_at, departures: [{ route_id, line, direction_id, stop_id, epoch_seconds, live, cancelled }] }`.
- `direction_id` is required by the installed tool. The Worker copies it from the feed when present, otherwise from the bundled GTFS trip/stop index in `proxy/query/src/gtfs-index.js`.

---

## Cloudflare account + secrets

1. Sign up → Workers free plan → note **Account ID**.
2. API token with **Workers Scripts Edit** and **D1 Edit** (account-scoped).
3. `export CLOUDFLARE_API_TOKEN='…'`

| Secret | Worker | How to set |
| --- | --- | --- |
| `SWIFTLY_API_KEY` | query | `wrangler secret put` (preferred) or `TF_VAR_swiftly_api_key` |
| `ADMIN_API_KEY` | auth | same pattern — only you use this for revoke |
| `CLOUDFLARE_API_TOKEN` | your machine / CI | env only |

**Upstream data**

| Source | Role | Notes |
| --- | --- | --- |
| [Swiftly GTFS-RT](https://developer.metro.net/api/) | Production live arrivals | Full-system trip updates for `lametro-rail`. Server-to-server only. Trip updates refresh about every 10 seconds; poll every 10–30 seconds and cache locally. |

The phone always talks to **our** Workers. Only `SWIFTLY_API_KEY` lives on the query Worker.

**State:** secrets passed through Terraform land in `*.tfstate` (gitignored). Prefer Wrangler for production secrets until remote encrypted state exists.

Refresh the direction index after Metro publishes a new GTFS feed:

```bash
python3 scripts/metro_data/build_proxy_index.py --refresh
```

---

## Deploy (local)

Remote state (S3) is required once CI is enabled — same backend as Actions:

```bash
cd infrastructure/cloudflare
cp backend.hcl.example backend.hcl    # bucket / key / region
cp terraform.tfvars.example terraform.tfvars
export CLOUDFLARE_API_TOKEN='…'
# AWS creds with read/write on the state bucket

terraform init -backend-config=backend.hcl
terraform plan
terraform apply
```

Worker app secrets (`SWIFTLY_API_KEY`, `ADMIN_API_KEY`) stay **out of Terraform** when using CI; set them with Wrangler or let Actions sync them (below). Schema: Workers also run `CREATE TABLE IF NOT EXISTS` on first use.

```bash
npx wrangler secret put SWIFTLY_API_KEY --name la-metro-query --config proxy/query/wrangler.toml
```

Smoke test:

```bash
AUTH=$(terraform output -raw auth_worker_url)
QUERY=$(terraform output -raw query_worker_url)
curl -sS "$AUTH/health"
curl -sS "$QUERY/health"
TOKEN=$(curl -sS -X POST "$AUTH/v1/register" | jq -r .token)
curl -sS -H "Authorization: Bearer $TOKEN" \
  "$QUERY/v1/station-departures?lat=34.0486&lon=-118.2587&route_ids=802&stop_ids=80211"
```

---

## GitHub Actions

Workflow: [`.github/workflows/proxy-deploy.yml`](../.github/workflows/proxy-deploy.yml)

| Event | What runs |
| --- | --- |
| PR touching `proxy/**` or `infrastructure/cloudflare/**` | Worker syntax/tests + `terraform plan` + comment on the PR |
| Push to `main` (same paths) or **workflow_dispatch** | `terraform apply` → Wrangler secret sync → `/health` checks |

### One-time AWS state bucket

```bash
# Example — adjust name/region
aws s3 mb s3://YOUR-TFSTATE-BUCKET --region us-west-2
aws s3api put-bucket-versioning --bucket YOUR-TFSTATE-BUCKET \
  --versioning-configuration Status=Enabled
aws s3api put-bucket-encryption --bucket YOUR-TFSTATE-BUCKET \
  --server-side-encryption-configuration \
  '{"Rules":[{"ApplyServerSideEncryptionByDefault":{"SSEAlgorithm":"AES256"}}]}'
```

IAM user/role for Actions: `s3:GetObject`, `PutObject`, `DeleteObject`, `ListBucket` on that prefix (add DynamoDB lock perms if you enable a lock table).

### Repository Variables

| Variable | Example |
| --- | --- |
| `CF_ACCOUNT_ID` | Cloudflare account id |
| `CF_WORKERS_SUBDOMAIN` | `your-name` for `*.your-name.workers.dev` |
| `AWS_REGION` | `us-west-2` |
| `TF_STATE_BUCKET` | bucket name |
| `TF_STATE_KEY` | `light-la-metro/cloudflare/terraform.tfstate` |

### Repository Secrets

| Secret | Purpose |
| --- | --- |
| `CLOUDFLARE_API_TOKEN` | Workers + D1 edit |
| `AWS_ACCESS_KEY_ID` / `AWS_SECRET_ACCESS_KEY` | S3 tfstate (or switch workflow to OIDC later) |
| `SWIFTLY_API_KEY` | Synced to query Worker via Wrangler after apply |
| `ADMIN_API_KEY` | Synced to auth Worker via Wrangler after apply |

Until the AWS/Cloudflare repository variables are set, plan/apply skip and the validate job still checks Worker JS.

---

## App wiring

1. On first launch (or if no token): `POST` auth `/v1/register`, persist `token` + `install_id`.
2. Departures: query Worker only, `Authorization: Bearer <token>`.
3. On `401`/`403`: clear token and re-register (or show error if revoked).

No Swiftly key and no admin key in the APK. The `/v1/station-departures` contract is unchanged, so installed tools keep working.

---

## Layout

```
proxy/
  schema.sql
  auth/src/index.js      mint + revoke
  query/src/index.js     validate + Swiftly snapshot cache
  query/src/swiftly.js   GTFS-RT → station JSON
  query/src/gtfs-index.js  generated trip/stop direction index
  auth|query/wrangler.toml
infrastructure/cloudflare/   Terraform: D1 + both Workers + S3 backend
.github/workflows/proxy-deploy.yml
```
