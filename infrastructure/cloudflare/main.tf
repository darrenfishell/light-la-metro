locals {
  auth_src          = "${path.module}/../../proxy/auth/src/index.js"
  query_src         = "${path.module}/../../proxy/query/src/index.js"
  query_swiftly_src = "${path.module}/../../proxy/query/src/swiftly.js"
  query_index_src   = "${path.module}/../../proxy/query/src/gtfs-index.js"

  d1_binding = {
    type = "d1"
    name = "DB"
    id   = cloudflare_d1_database.installs.id
  }

  auth_secrets = var.admin_api_key != "" ? [
    {
      type = "secret_text"
      name = "ADMIN_API_KEY"
      text = var.admin_api_key
    }
  ] : []

  query_secrets = concat(
    var.transit_api_key != "" ? [
      {
        type = "secret_text"
        name = "TRANSIT_API_KEY"
        text = var.transit_api_key
      }
    ] : [],
    var.swiftly_api_key != "" ? [
      {
        type = "secret_text"
        name = "SWIFTLY_API_KEY"
        text = var.swiftly_api_key
      }
    ] : [],
  )
}

resource "cloudflare_d1_database" "installs" {
  account_id = var.account_id
  name       = var.d1_name

  read_replication = {
    mode = "disabled"
  }
}

# --- Auth Worker (mint / revoke tokens) ---

resource "cloudflare_worker" "auth" {
  account_id = var.account_id
  name       = var.auth_worker_name

  subdomain = {
    enabled          = true
    previews_enabled = false
  }
}

resource "cloudflare_worker_version" "auth" {
  account_id         = var.account_id
  worker_id          = cloudflare_worker.auth.id
  compatibility_date = var.compatibility_date
  main_module        = "index.js"

  modules = [
    {
      name         = "index.js"
      content_type = "application/javascript+module"
      content_file = local.auth_src
    }
  ]

  bindings = concat([local.d1_binding], local.auth_secrets)
}

resource "cloudflare_workers_deployment" "auth" {
  account_id  = var.account_id
  script_name = cloudflare_worker.auth.name
  strategy    = "percentage"

  versions = [
    {
      percentage = 100
      version_id = cloudflare_worker_version.auth.id
    }
  ]
}

# --- Query Worker (validate token → Swiftly snapshot) ---

resource "cloudflare_worker" "query" {
  account_id = var.account_id
  name       = var.query_worker_name

  subdomain = {
    enabled          = true
    previews_enabled = false
  }
}

resource "cloudflare_worker_version" "query" {
  account_id         = var.account_id
  worker_id          = cloudflare_worker.query.id
  compatibility_date = var.compatibility_date
  main_module        = "index.js"

  modules = [
    {
      name         = "index.js"
      content_type = "application/javascript+module"
      content_file = local.query_src
    },
    {
      name         = "swiftly.js"
      content_type = "application/javascript+module"
      content_file = local.query_swiftly_src
    },
    {
      name         = "gtfs-index.js"
      content_type = "application/javascript+module"
      content_file = local.query_index_src
    }
  ]

  bindings = concat([local.d1_binding], local.query_secrets)
}

resource "cloudflare_workers_deployment" "query" {
  account_id  = var.account_id
  script_name = cloudflare_worker.query.name
  strategy    = "percentage"

  versions = [
    {
      percentage = 100
      version_id = cloudflare_worker_version.query.id
    }
  ]
}

# Refresh Swiftly once a minute. Phone requests only read the D1 snapshot.
resource "cloudflare_workers_cron_trigger" "query" {
  account_id  = var.account_id
  script_name = cloudflare_worker.query.name
  schedules = [
    {
      cron = "* * * * *"
    }
  ]

  depends_on = [cloudflare_workers_deployment.query]
}
