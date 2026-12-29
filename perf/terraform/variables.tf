variable "region" {
  description = "DigitalOcean region for every droplet."
  type        = string
  default     = "nyc3"
}

variable "vpc_ip_range" {
  description = "Private range for the perf VPC. Must not overlap another VPC in the region."
  type        = string
  default     = "10.42.0.0/24"
}

variable "ssh_key_fingerprints" {
  description = "Fingerprints of SSH keys already in the DigitalOcean account (doctl compute ssh-key list)."
  type        = list(string)
}

variable "admin_cidrs" {
  description = "Addresses allowed to SSH in, e.g. [\"203.0.113.7/32\"]. Nothing else is open to the internet."
  type        = list(string)
}

variable "git_url" {
  description = "Losergrid repository the API and harness are built from."
  type        = string
  default     = "https://github.com/losergrid/losergrid.git"
}

variable "git_ref" {
  description = "Branch, tag or commit to test. Recorded in the report environment."
  type        = string
  default     = "main"
}

variable "cassandra_nodes" {
  description = "Number of Cassandra nodes. The replication factor is min(3, nodes)."
  type        = number
  default     = 3
}

variable "cassandra_size" {
  description = "Cassandra droplet size. s-4vcpu-8gb (shared CPU) or g-4vcpu-16gb (dedicated)."
  type        = string
  default     = "s-4vcpu-8gb"
}

variable "cassandra_heap" {
  description = "Cassandra MAX_HEAP_SIZE. About a quarter to half of the droplet's memory."
  type        = string
  default     = "3G"
}

variable "api_nodes" {
  description = "Number of Losergrid API nodes. k6 spreads requests over all of them."
  type        = number
  default     = 2
}

variable "api_size" {
  type    = string
  default = "s-2vcpu-4gb"
}

variable "services_size" {
  description = "Droplet for OpenSearch, NATS and RustFS."
  type        = string
  default     = "s-4vcpu-8gb"
}

variable "loadgen_size" {
  description = "Load generator, Prometheus and Grafana. Must not be the bottleneck: watch its CPU."
  type        = string
  default     = "s-4vcpu-8gb"
}

variable "superuser_password" {
  description = "Losergrid system administrator password on the perf cluster."
  type        = string
  sensitive   = true
}
