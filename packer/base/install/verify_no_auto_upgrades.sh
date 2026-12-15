#!/bin/bash
# Prove, on the rebooted builder, that nothing upgrades packages or restarts services by itself.
#
# Run it after the reboot, next to verify_primary_eni_boot.sh: the masks and the config files must
# have survived a boot, and a failure here fails the bake. See disable_unattended_upgrades.sh for
# why a lab host must not upgrade or restart packages during a test.
#
# APT_CONF_DIR and NEEDRESTART_CONF_DIR exist for the tests; the bake uses the real /etc paths.
set -euo pipefail

echo "=== Running: verify_no_auto_upgrades.sh ==="

APT_CONF_DIR="${APT_CONF_DIR:-/etc/apt/apt.conf.d}"
NEEDRESTART_CONF_DIR="${NEEDRESTART_CONF_DIR:-/etc/needrestart/conf.d}"

fail() {
    echo "ERROR: $1"
    exit 1
}

for timer in apt-daily.timer apt-daily-upgrade.timer; do
    state="$(systemctl is-enabled "${timer}" 2>&1 || true)"
    [[ "${state}" == "masked" ]] || fail "${timer} is not masked (is-enabled says: ${state})"
done

state="$(systemctl is-enabled unattended-upgrades.service 2>&1 || true)"
[[ "${state}" == "disabled" || "${state}" == "masked" ]] \
    || fail "unattended-upgrades.service is not disabled (is-enabled says: ${state})"

AUTO="${APT_CONF_DIR}/20auto-upgrades"
[[ -f "${AUTO}" ]] || fail "${AUTO} is missing"
for key in Update-Package-Lists Unattended-Upgrade; do
    grep -qE "^APT::Periodic::${key}[[:space:]]+\"0\";" "${AUTO}" \
        || fail "${AUTO} does not set APT::Periodic::${key} to \"0\": $(tr '\n' ' ' <"${AUTO}")"
done

DROPIN="${NEEDRESTART_CONF_DIR}/50-edl-list-only.conf"
grep -qsE "^\\\$nrconf\{restart\}[[:space:]]*=[[:space:]]*'l';" "${DROPIN}" \
    || fail "${DROPIN} is missing or does not set \$nrconf{restart} = 'l'"

echo "✓ apt timers are masked, periodic upgrades are 0 and needrestart only lists"
echo "✓ verify_no_auto_upgrades.sh completed successfully"
