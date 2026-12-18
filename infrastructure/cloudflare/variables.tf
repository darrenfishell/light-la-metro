variable "account_id" {
  type        = string
  description = "Cloudflare account ID (Workers & Pages → Overview)."
}

variable "workers_subdomain" {
  type        = string
  description = "Account-wide *.workers.dev label, e.g. darrenfishell"
}

variable "auth_worker_name" {
  type        = string
  description = "Auth Worker name (issues install tokens)."
  default     = "la-metro-auth"
}

variable "query_worker_name" {
  type        = string
  description = "Query Worker name (validates tokens, proxies Transit)."
  default     = "la-metro-query"
}

variable "d1_name" {
  type        = string
  description = "Shared D1 database name for install tokens."
  default     = "la-metro-installs"
}

variable "compatibility_date" {
  type        = string
  description = "Workers compatibility date."
  default     = "2025-12-01"
}

variable "transit_api_key" {
  type        = string
  description = "Transit App API key for the query Worker. Prefer wrangler secret put to keep it out of state."
  sensitive   = true
  default     = ""
}

variable "admin_api_key" {
  type        = string
  description = "Operator key for POST /v1/revoke on the auth Worker (header X-Admin-Key)."
  sensitive   = true
  default     = ""
}
