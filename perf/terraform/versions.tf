terraform {
  required_version = ">= 1.5"

  required_providers {
    digitalocean = {
      source  = "digitalocean/digitalocean"
      version = "~> 2.81"
    }
    tls = {
      source  = "hashicorp/tls"
      version = "~> 4.0"
    }
  }
  # Local state on purpose: the perf cluster lives for hours, then `terraform destroy`.
}

# Reads DIGITALOCEAN_TOKEN from the environment.
provider "digitalocean" {}
