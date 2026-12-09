# A throwaway Losergrid cluster for performance tests:
#   cassandra-N   Apache Cassandra 5, one container per droplet, replication factor min(3, N)
#   services      Solr 9 (SolrCloud, embedded ZooKeeper), NATS JetStream, RustFS
#   api-N         Losergrid API, built from git_ref on the droplet
#   loadgen       k6 (perf/run.sh), Prometheus and Grafana
# Only SSH from admin_cidrs is open to the internet; everything else talks over the VPC.

locals {
  common             = file("${path.module}/cloud-init/common.sh")
  tag                = "losergrid-perf"
  image              = "ubuntu-24-04-x64"
  rf                 = min(3, var.cassandra_nodes)
  cassandra_droplets = concat([digitalocean_droplet.cassandra_seed], digitalocean_droplet.cassandra_peer)
  seed_ip            = digitalocean_droplet.cassandra_seed.ipv4_address_private
  cassandra          = join(",", [for d in local.cassandra_droplets : "${d.ipv4_address_private}:9042"])
  services_ip        = digitalocean_droplet.services.ipv4_address_private
}

resource "digitalocean_vpc" "perf" {
  name     = "losergrid-perf"
  region   = var.region
  ip_range = var.vpc_ip_range
}

# All API nodes must sign tokens with the same key.
resource "tls_private_key" "jwt" {
  algorithm = "ED25519"
}

# Lets the load generator run nodetool on the Cassandra nodes over SSH.
resource "tls_private_key" "loadgen_ssh" {
  algorithm = "ED25519"
}

resource "digitalocean_droplet" "cassandra_seed" {
  name     = "lg-perf-cassandra-0"
  region   = var.region
  size     = var.cassandra_size
  image    = local.image
  vpc_uuid = digitalocean_vpc.perf.id
  ssh_keys = var.ssh_key_fingerprints
  tags     = [local.tag, "${local.tag}-cassandra"]
  user_data = templatefile("${path.module}/cloud-init/cassandra.sh.tftpl", {
    common         = local.common
    index          = 0
    seed           = ""
    heap           = var.cassandra_heap
    loadgen_pubkey = tls_private_key.loadgen_ssh.public_key_openssh
  })
}

resource "digitalocean_droplet" "cassandra_peer" {
  count    = var.cassandra_nodes - 1
  name     = "lg-perf-cassandra-${count.index + 1}"
  region   = var.region
  size     = var.cassandra_size
  image    = local.image
  vpc_uuid = digitalocean_vpc.perf.id
  ssh_keys = var.ssh_key_fingerprints
  tags     = [local.tag, "${local.tag}-cassandra"]
  user_data = templatefile("${path.module}/cloud-init/cassandra.sh.tftpl", {
    common         = local.common
    index          = count.index + 1
    seed           = digitalocean_droplet.cassandra_seed.ipv4_address_private
    heap           = var.cassandra_heap
    loadgen_pubkey = tls_private_key.loadgen_ssh.public_key_openssh
  })
}

resource "digitalocean_droplet" "services" {
  name     = "lg-perf-services"
  region   = var.region
  size     = var.services_size
  image    = local.image
  vpc_uuid = digitalocean_vpc.perf.id
  ssh_keys = var.ssh_key_fingerprints
  tags     = [local.tag]
  user_data = templatefile("${path.module}/cloud-init/services.sh.tftpl", {
    common  = local.common
    git_url = var.git_url
    git_ref = var.git_ref
  })
}

resource "digitalocean_droplet" "api" {
  count    = var.api_nodes
  name     = "lg-perf-api-${count.index}"
  region   = var.region
  size     = var.api_size
  image    = local.image
  vpc_uuid = digitalocean_vpc.perf.id
  ssh_keys = var.ssh_key_fingerprints
  tags     = [local.tag]
  user_data = templatefile("${path.module}/cloud-init/api.sh.tftpl", {
    common             = local.common
    index              = count.index
    git_url            = var.git_url
    git_ref            = var.git_ref
    cassandra          = local.cassandra
    replication        = "{'class': 'NetworkTopologyStrategy', 'dc1': ${local.rf}}"
    services_ip        = local.services_ip
    superuser_password = var.superuser_password
    jwt_private        = tls_private_key.jwt.private_key_pem
    jwt_public         = tls_private_key.jwt.public_key_pem
  })
}

resource "digitalocean_droplet" "loadgen" {
  name     = "lg-perf-loadgen"
  region   = var.region
  size     = var.loadgen_size
  image    = local.image
  vpc_uuid = digitalocean_vpc.perf.id
  ssh_keys = var.ssh_key_fingerprints
  tags     = [local.tag]
  user_data = templatefile("${path.module}/cloud-init/loadgen.sh.tftpl", {
    common          = local.common
    git_url         = var.git_url
    git_ref         = var.git_ref
    api_targets     = [for d in digitalocean_droplet.api : "${d.ipv4_address_private}:8080"]
    lg_urls         = join(",", [for d in digitalocean_droplet.api : "http://${d.ipv4_address_private}:8080"])
    cassandra0      = local.seed_ip
    cassandra_ips   = join(",", [for d in local.cassandra_droplets : d.ipv4_address_private])
    loadgen_ssh_key = tls_private_key.loadgen_ssh.private_key_openssh
    environment = templatefile("${path.module}/environment.md.tftpl", {
      region          = var.region
      git_ref         = var.git_ref
      cassandra_nodes = var.cassandra_nodes
      cassandra_size  = var.cassandra_size
      cassandra_heap  = var.cassandra_heap
      rf              = local.rf
      api_nodes       = var.api_nodes
      api_size        = var.api_size
      services_size   = var.services_size
      loadgen_size    = var.loadgen_size
    })
  })
}

resource "digitalocean_firewall" "perf" {
  name = "losergrid-perf"
  tags = [local.tag]

  inbound_rule {
    protocol         = "tcp"
    port_range       = "22"
    source_addresses = var.admin_cidrs
  }
  inbound_rule {
    protocol         = "tcp"
    port_range       = "1-65535"
    source_addresses = [var.vpc_ip_range]
  }
  inbound_rule {
    protocol         = "udp"
    port_range       = "1-65535"
    source_addresses = [var.vpc_ip_range]
  }
  inbound_rule {
    protocol         = "icmp"
    source_addresses = [var.vpc_ip_range]
  }

  outbound_rule {
    protocol              = "tcp"
    port_range            = "1-65535"
    destination_addresses = ["0.0.0.0/0", "::/0"]
  }
  outbound_rule {
    protocol              = "udp"
    port_range            = "1-65535"
    destination_addresses = ["0.0.0.0/0", "::/0"]
  }
  outbound_rule {
    protocol              = "icmp"
    destination_addresses = ["0.0.0.0/0", "::/0"]
  }

  # Attach only once the droplets exist, so cloud-init downloads are not blocked mid-boot.
  depends_on = [digitalocean_droplet.loadgen]
}
