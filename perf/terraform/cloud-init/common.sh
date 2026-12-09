# Shared first-boot steps, inlined into each droplet's user data.
export DEBIAN_FRONTEND=noninteractive
apt-get update -q
apt-get install -yq docker.io docker-buildx docker-compose-v2 git jq netcat-openbsd
systemctl enable --now docker
PRIVATE_IP=$(curl -s http://169.254.169.254/metadata/v1/interfaces/private/0/ipv4/address)
export PRIVATE_IP
