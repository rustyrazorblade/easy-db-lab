#!/bin/bash
# Prove the primary ENI boot path on the real image, after a reboot.
#
# WHY A REBOOT: configure_cilium_eni_networkd.sh runs edl-primary-eni-network once at bake time,
# but it reads the instance data that cloud-init wrote when this builder booted, with the
# cloud-init the SOURCE image shipped. prepare_instance.sh then upgrades packages, and a newer
# cloud-init writes different instance data on the next boot. cloud-init 26.2 (CVE-2026-122155)
# redacts the whole "ds" key in instance-data.json: the 2026-12-13 bake passed its bake-time check
# on the old file, and every node booted from that AMI had no network. A reboot makes the installed
# cloud-init (cloud-init-local) write the instance data again, and edl-primary-eni-network.service
# read it, exactly as a node does at boot.
#
# Run it after the reboot, as the last check before the image cleanup. SSH reaching the builder
# again already needs the primary ENI to have DHCP, so a boot with no 05- file fails the bake before
# this script runs; this script then says why when the link is up but the unit did not do its job.
set -euo pipefail

echo "=== Running: verify_primary_eni_boot.sh ==="

UNIT_NAME="edl-primary-eni-network.service"
RUN_PRIMARY="/run/systemd/network/05-cilium-eni-primary.network"

fail() {
    echo "ERROR: $1"
    exit 1
}

# The boot id the provisioner before the reboot recorded must differ: a pause alone does not prove
# the builder rebooted, and an unrebooted check would repeat the stale-instance-data false pass.
BOOT_ID_FILE="/var/tmp/edl-bake-boot-id"
[[ -f "${BOOT_ID_FILE}" ]] || fail "${BOOT_ID_FILE} is missing: the pre-reboot provisioner did not run"
[[ "$(cat "${BOOT_ID_FILE}")" != "$(cat /proc/sys/kernel/random/boot_id)" ]] \
    || fail "the builder did not reboot: the boot id is unchanged"
sudo rm -f "${BOOT_ID_FILE}"

result="$(systemctl show -p Result --value "${UNIT_NAME}")"
exit_status="$(systemctl show -p ExecMainStatus --value "${UNIT_NAME}")"
[[ "${result}" == "success" && "${exit_status}" == "0" ]] \
    || fail "${UNIT_NAME} did not succeed at boot (Result=${result}, ExecMainStatus=${exit_status}): $(journalctl -b -u "${UNIT_NAME}" --no-pager 2>&1 | tr '\n' ' ')"

[[ -f "${RUN_PRIMARY}" ]] || fail "${RUN_PRIMARY} was not written at boot"
grep -qE '^PermanentMACAddress=([[:xdigit:]]{2}:){5}[[:xdigit:]]{2}$' "${RUN_PRIMARY}" \
    || fail "${RUN_PRIMARY} has no PermanentMACAddress line: $(tr '\n' ' ' <"${RUN_PRIMARY}")"
grep -qx 'DHCP=ipv4' "${RUN_PRIMARY}" || fail "${RUN_PRIMARY} has no DHCP=ipv4 line"

primary_link="$(ip -o route show default | awk '{for (i = 1; i < NF; i++) if ($i == "dev") { print $(i + 1); exit }}')"
[[ -n "${primary_link}" ]] || fail "no default route after the reboot"
# Captured first: under pipefail, grep -q closing the pipe early would fail the pipeline.
status="$(networkctl status --no-pager "${primary_link}" 2>&1 || true)"
grep -qF "Network File: ${RUN_PRIMARY}" <<<"${status}" \
    || fail "networkctl status ${primary_link} does not name ${RUN_PRIMARY}: $(tr '\n' ' ' <<<"${status}")"

echo "✓ after a reboot ${UNIT_NAME} wrote ${RUN_PRIMARY} and the primary link ${primary_link} uses it"
echo "✓ verify_primary_eni_boot.sh completed successfully"
