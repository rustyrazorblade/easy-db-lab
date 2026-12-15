#!/bin/bash
# Prove that nothing upgrades packages or restarts services by itself.
#
# Run it on the base builder after the reboot (next to verify_primary_eni_boot.sh), and on the
# cassandra builder as the last step before the image cleanup: the cassandra bake upgrades and
# installs packages again, so the base image's check says nothing about it. It is installed in the
# base image as /usr/local/sbin/edl-verify-no-auto-upgrades because the cassandra template cannot
# reach the base tree (Packer mounts only the template's own directory). A failure fails the bake.
# See disable_unattended_upgrades.sh for why a lab host must not upgrade or restart packages.
#
# APT_CONF_DIR, NEEDRESTART_CONF_DIR and NEEDRESTART_MAIN_CONF exist for the tests; the bake uses
# the real /etc paths.
set -euo pipefail

echo "=== Running: verify_no_auto_upgrades.sh ==="

APT_CONF_DIR="${APT_CONF_DIR:-/etc/apt/apt.conf.d}"
NEEDRESTART_CONF_DIR="${NEEDRESTART_CONF_DIR:-/etc/needrestart/conf.d}"
NEEDRESTART_MAIN_CONF="${NEEDRESTART_MAIN_CONF:-/etc/needrestart/needrestart.conf}"

fail() {
    echo "ERROR: $1"
    exit 1
}

for unit in apt-daily.timer apt-daily-upgrade.timer unattended-upgrades.service; do
    state="$(systemctl is-enabled "${unit}" 2>/dev/null || true)"
    [[ "${state}" == "masked" ]] || fail "${unit} is not masked (is-enabled says: ${state:-nothing})"
done

AUTO="${APT_CONF_DIR}/20auto-upgrades"
[[ -f "${AUTO}" ]] || fail "${AUTO} is missing"
for key in Update-Package-Lists Unattended-Upgrade; do
    grep -qE "^APT::Periodic::${key}[[:space:]]+\"0\";" "${AUTO}" \
        || fail "${AUTO} does not set APT::Periodic::${key} to \"0\": $(tr '\n' ' ' <"${AUTO}")"
    # The effective value, after every other apt.conf.d file and /etc/apt/apt.conf has had a say.
    effective="$(apt-config shell value "APT::Periodic::${key}")"
    [[ "${effective}" == "value='0'" ]] \
        || fail "the effective APT::Periodic::${key} is not 0 (apt-config says: ${effective:-unset})"
done

DROPIN="${NEEDRESTART_CONF_DIR}/50-edl-list-only.conf"
[[ -f "${DROPIN}" ]] || fail "${DROPIN} is missing"
grep -qE "^\\\$nrconf\{restart\}[[:space:]]*=[[:space:]]*'l';" "${DROPIN}" \
    || fail "${DROPIN} does not set \$nrconf{restart} = 'l': $(tr '\n' ' ' <"${DROPIN}")"

# Any other file that sets restart to something else can override the drop-in (conf.d is read in
# sorted order after the main file), so every file is checked, not just ours.
for conf in "${NEEDRESTART_MAIN_CONF}" "${NEEDRESTART_CONF_DIR}"/*.conf; do
    [[ -f "${conf}" ]] || continue
    bad="$(grep -E "^[[:space:]]*\\\$nrconf\{restart\}" "${conf}" | grep -vE "=[[:space:]]*'l';" || true)"
    [[ -z "${bad}" ]] || fail "${conf} sets needrestart to restart services: ${bad}"
done

# snapd, when installed, must hold its automatic refreshes indefinitely (amazon-ssm-agent is a snap).
# `snap refresh --hold` with no duration makes `snap refresh --time` print `hold: forever`.
if command -v snap >/dev/null; then
    snap_times="$(snap refresh --time 2>/dev/null || true)"
    grep -qx 'hold: forever' <<<"${snap_times}" \
        || fail "snap auto-refresh is not held (snap refresh --time: $(tr '\n' ' ' <<<"${snap_times}"))"
fi

echo "✓ apt timers and unattended-upgrades are masked, periodic upgrades are 0, needrestart only lists, snap refresh is held"
echo "✓ verify_no_auto_upgrades.sh completed successfully"
