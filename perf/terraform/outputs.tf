output "loadgen_ip" {
  description = "SSH here to run the harness: ssh root@<ip>"
  value       = digitalocean_droplet.loadgen.ipv4_address
}

output "tunnel" {
  description = "Grafana on http://localhost:3000 and Prometheus on http://localhost:9090 while this runs."
  value       = "ssh -N -L 3000:localhost:3000 -L 9090:localhost:9090 root@${digitalocean_droplet.loadgen.ipv4_address}"
}

output "cassandra_ips" {
  value = [for d in local.cassandra_droplets : d.ipv4_address]
}

output "api_ips" {
  value = [for d in digitalocean_droplet.api : d.ipv4_address]
}

output "services_ip" {
  value = digitalocean_droplet.services.ipv4_address
}

output "hourly_cost_hint" {
  description = "Look up the sizes in the DigitalOcean price list; droplets bill per second."
  value       = "${var.cassandra_nodes} x ${var.cassandra_size}, ${var.api_nodes} x ${var.api_size}, 1 x ${var.services_size}, 1 x ${var.loadgen_size}"
}
