locals {
  auth_src  = "${path.module}/../../proxy/auth/src/index.js"
  query_src = "${path.module}/../../proxy/query/src/index.js"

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

  query_secrets = var.transit_api_key != "" ? [
    {
      type = "secret_text"
      name = "TRANSIT_API_KEY"
      text = var.transit_api_key
    }
  ] : []
}

resource "cloudflare_workers_subdomain" "account" {
  account_id = var.account_id
  subdomain  = var.workers_subdomain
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

  depends_on = [cloudflare_workers_subdomain.account]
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

# --- Query Worker (validate token → Transit) ---

resource "cloudflare_worker" "query" {
  account_id = var.account_id
  name       = var.query_worker_name

  subdomain = {
    enabled          = true
    previews_enabled = false
  }

  depends_on = [cloudflare_workers_subdomain.account]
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
