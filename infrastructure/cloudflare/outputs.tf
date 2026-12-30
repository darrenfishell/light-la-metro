output "d1_database_id" {
  value = cloudflare_d1_database.installs.id
}

output "d1_database_name" {
  value = cloudflare_d1_database.installs.name
}

output "auth_worker_url" {
  description = "Token issuance Worker (POST /v1/register)."
  value       = try(cloudflare_worker.auth.subdomain.url, "https://${var.auth_worker_name}.${var.workers_subdomain}.workers.dev")
}

output "query_worker_url" {
  description = "Departures Worker (GET /v1/station-departures with Bearer token)."
  value       = try(cloudflare_worker.query.subdomain.url, "https://${var.query_worker_name}.${var.workers_subdomain}.workers.dev")
}

output "auth_health_url" {
  value = "${try(cloudflare_worker.auth.subdomain.url, "https://${var.auth_worker_name}.${var.workers_subdomain}.workers.dev")}/health"
}

output "query_health_url" {
  value = "${try(cloudflare_worker.query.subdomain.url, "https://${var.query_worker_name}.${var.workers_subdomain}.workers.dev")}/health"
}
