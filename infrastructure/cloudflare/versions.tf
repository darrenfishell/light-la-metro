terraform {
  required_version = ">= 1.7.0"

  required_providers {
    cloudflare = {
      source  = "cloudflare/cloudflare"
      version = "~> 5.30"
    }
  }

  # Remote state for GitHub Actions + shared local applies.
  # Configure with: terraform init -backend-config=backend.hcl
  # (see backend.hcl.example). Until then, `terraform init -backend=false` for
  # throwaway local experiments only.
  backend "s3" {}
}
