#!/bin/bash
# Generate self-signed TLS certificate for container registry.
# The CLI copies $CERT_DIR/registry.crt to the cluster's object store afterwards.
# Arguments: REGISTRY_IP CERT_DIR

set -ex

REGISTRY_IP=$1
CERT_DIR=$2

echo "Generating certificate for IP: $REGISTRY_IP"
echo "Certificate directory: $CERT_DIR"

sudo mkdir -p "$CERT_DIR"

# Generate self-signed certificate with IP SAN
sudo openssl req -newkey rsa:4096 -nodes -sha256 \
    -keyout "$CERT_DIR/registry.key" \
    -x509 -days 365 \
    -out "$CERT_DIR/registry.crt" \
    -subj "/CN=$REGISTRY_IP" \
    -addext "subjectAltName=IP:$REGISTRY_IP" \
    2>&1

sudo chmod 600 "$CERT_DIR/registry.key"
sudo chmod 644 "$CERT_DIR/registry.crt"

echo "Certificate generated successfully"
ls -la "$CERT_DIR/"
