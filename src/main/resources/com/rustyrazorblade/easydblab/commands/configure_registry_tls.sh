#!/bin/bash
# Configure containerd and K3s to trust the registry's TLS certificate.
# The CLI has already installed the CA certificate at $CERT_DIR/ca.crt.
# Arguments: REGISTRY_HOST REGISTRY_PORT

set -e

REGISTRY_HOST=$1
REGISTRY_PORT=$2

CERT_DIR="/etc/containerd/certs.d/${REGISTRY_HOST}:${REGISTRY_PORT}"

if [ ! -s "$CERT_DIR/ca.crt" ]; then
    echo "Registry CA certificate missing at $CERT_DIR/ca.crt" >&2
    exit 1
fi

# Create hosts.toml configuration for containerd
sudo tee "$CERT_DIR/hosts.toml" > /dev/null <<EOF
server = "https://${REGISTRY_HOST}:${REGISTRY_PORT}"

[host."https://${REGISTRY_HOST}:${REGISTRY_PORT}"]
  ca = "$CERT_DIR/ca.crt"
EOF

# Configure K3s registry mirror with HTTPS
# This must be done before K3s starts so it picks up the configuration
sudo mkdir -p /etc/rancher/k3s
sudo tee /etc/rancher/k3s/registries.yaml > /dev/null <<EOF
mirrors:
  "${REGISTRY_HOST}:${REGISTRY_PORT}":
    endpoint:
      - "https://${REGISTRY_HOST}:${REGISTRY_PORT}"
configs:
  "${REGISTRY_HOST}:${REGISTRY_PORT}":
    tls:
      ca_file: "$CERT_DIR/ca.crt"
EOF
echo "✓ K3s registry configuration written to /etc/rancher/k3s/registries.yaml"

# Restart containerd to apply changes (if running)
if systemctl is-active --quiet containerd; then
    sudo systemctl restart containerd
    echo "Containerd restarted"
else
    echo "Containerd not running yet, skipping restart"
fi
