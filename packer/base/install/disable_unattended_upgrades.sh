#!/bin/bash
# Turn off every mechanism that upgrades packages or restarts services on a running lab host.
#
# WHY: a lab host must not upgrade or restart packages during a test, and every host of a cluster
# keeps the same package versions. Ubuntu's apt-daily-upgrade.timer runs unattended-upgrade about
# once a day; needrestart then restarts every service that maps an upgraded library, which
# restarted Cassandra twice on 5 of 6 nodes (no drain, 40 s outage) and restarted chrony on every
# host (a 32 s loss of clock sync). Snap auto-refresh is held for the same reason: amazon-ssm-agent
# is a snap, and a refresh mid-test can drop an SSM session. Package upgrades happen only while the
# image is baked (prepare_instance.sh), never on a running host.
#
# Run it after every step that installs packages, so a later package step cannot turn the timers
# on again. verify_no_auto_upgrades.sh checks the result (base: after the reboot; cassandra: last
# step before the cleanup).
#
# APT_CONF_DIR and NEEDRESTART_CONF_DIR exist for the tests, which run this script against a
# sandbox with stubbed sudo, systemctl, snap and debconf-set-selections; the bake uses the real /etc
# paths.
set -euo pipefail

echo "=== Running: disable_unattended_upgrades.sh ==="

APT_CONF_DIR="${APT_CONF_DIR:-/etc/apt/apt.conf.d}"
NEEDRESTART_CONF_DIR="${NEEDRESTART_CONF_DIR:-/etc/needrestart/conf.d}"

# Masking works whether or not the unit exists (it links the name to /dev/null), so a minimal image
# without unattended-upgrades installed is fine.
sudo systemctl mask --now apt-daily.timer apt-daily-upgrade.timer unattended-upgrades.service

sudo mkdir -p "${APT_CONF_DIR}" "${NEEDRESTART_CONF_DIR}"
sudo tee "${APT_CONF_DIR}/20auto-upgrades" >/dev/null <<'CONF'
APT::Periodic::Update-Package-Lists "0";
APT::Periodic::Unattended-Upgrade "0";
CONF

# The unattended-upgrades postinst rewrites 20auto-upgrades from this debconf answer, so a later
# reinstall of the package writes "0" too.
echo 'unattended-upgrades unattended-upgrades/enable_auto_updates boolean false' | sudo debconf-set-selections

# List the services that need a restart and restart none: a manual apt run on a host never
# restarts the database.
sudo tee "${NEEDRESTART_CONF_DIR}/50-edl-list-only.conf" >/dev/null <<'CONF'
$nrconf{restart} = 'l';
CONF

if command -v snap >/dev/null; then
    sudo snap refresh --hold
else
    echo "snapd is not installed: no snap refresh to hold"
fi

echo "✓ disable_unattended_upgrades.sh completed successfully"
