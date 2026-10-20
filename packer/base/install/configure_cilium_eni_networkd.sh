#!/bin/bash
# Leave Cilium's runtime-attached secondary ENIs unmanaged by the OS network stack.
#
# WHY: In Cilium ENI IPAM native-routing mode the cilium-operator attaches a SECOND ENI
# (ens6) to a node at runtime once it runs more than ~7 pods. On our Ubuntu Nitro image,
# systemd-networkd (fed by cloud-init/netplan) then DHCPs ens6 and installs a COMPETING
# default route. That multi-homes the host and breaks IMDS, egress, and the node's
# kubelet->apiserver channel -> the node goes NotReady, observability pods never become
# Ready, and `up` fails at GrafanaUpdateConfig. Cilium documents this exact requirement:
# "AWS ENI" -> "Node Configuration" says the OS must NOT manage newly attached ENI devices
# (https://docs.cilium.io -> Installation -> AWS ENI). We satisfy it by having networkd
# fully own the PRIMARY interface and mark every SECONDARY ENI Unmanaged so Cilium owns them.
#
# PRECEDENCE (why the 05-/06- prefixes matter): cloud-init/netplan renders
# /run/systemd/network/10-netplan-ens6.network which DHCPs ens6. systemd-networkd selects
# the LEXICALLY-FIRST matching .network file per link across all config dirs, so our files
# MUST sort before 10-netplan-*. The 05-/06- prefixes guarantee that; a 99- file would lose
# and never take effect.
#
# MATCH BY DRIVER, NOT NAME (why 06- says Driver=ena): a hotplugged ENI first appears as eth0
# and is renamed to ens6 moments later. networkd configures the link under its FIRST name, so a
# Name=ens[6-9] match arrives too late: by the rename the address, a second default route, and a
# duplicate subnet route are already installed and Unmanaged=yes does not remove them. Driver=ena
# matches the ENI under whatever name it has. The 05- file claims the primary and sorts first, so
# the primary stays managed; every OTHER ENA interface falls through to 06- and is unmanaged.
#
# MATCH THE PRIMARY BY MAC, NOT NAME (why 05- is written at boot): the primary's name depends on
# the instance type. Most types name it ens5, but i7ie.2xlarge names it enp39s0. A 05- file that
# matched Name=ens5 let 06- claim enp39s0, so the node never got an address and failed its EC2
# reachability check. The helper easydblab-primary-nic runs at every boot, after cloud-init's local
# stage and before systemd-networkd, and writes /run/systemd/network/05-easydblab-primary.network
# with the primary's MAC. It takes the MAC from cloud-init's cached EC2 metadata (the interface
# with device-number 0), else from the MAC it saved on an earlier boot if that interface is still
# present, else from the only ENA interface present. At first boot only the primary is attached,
# so the last rule is exact there. With none of these it writes nothing and exits non-zero, rather
# than guess and give a Cilium ENI the default route.
#
# CLOUD-INIT HOTPLUG (why the cloud.cfg.d drop-in): Ubuntu's cloud-init enables install_hotplug,
# so on every ENI attach it re-renders /etc/netplan/50-cloud-init.yaml from IMDS. That rendering
# lists every Cilium pod IP as a static address on the primary and gives the new ENI DHCP plus its
# own routing-policy tables. Our 05-/06- files win networkd's first-match selection over the
# 10-netplan-* output, but the safe thing is for the rendering never to happen: the drop-in
# removes `hotplug` from updates.network.when, leaving first boot and reboot rendering intact so
# cloud-init still writes the metadata the helper reads. install_hotplug stays in cloud.cfg; with
# hotplug absent from the `when` list the module removes its udev rule.
#
# ROBUSTNESS (why drop-ins in /etc): the 06- drop-in, the helper and its unit live in /etc and
# /usr/local so they persist in the baked image and survive reboots. The 05- file lives in /run and
# is written again at each boot, so the image never carries the builder's MAC.
#
# TIMING: ens6 is attached at RUNTIME (post-boot), so these drop-ins must PRE-EXIST in the
# image. This therefore belongs in the BASE AMI provisioning, not a post-attach hook.
#
# INERT ON FLANNEL: on a Flannel node the only ENA interface is the primary, which 05- claims, so
# 06- matches nothing and the hotplug drop-in has no attach event to act on. The 05- file just gives
# the primary normal DHCP, which is what a Flannel node wants anyway. Hence this is safe to bake
# unconditionally into the base AMI -- no CNI conditional needed.
#
# The output directories can be changed through NET_DIR, CLOUD_CFG_DIR, SBIN_DIR and UNIT_DIR, so
# configure_cilium_eni_networkd.test.sh can run this in a sandbox.
set -euo pipefail

echo "=== Running: configure_cilium_eni_networkd.sh ==="

NET_DIR="${NET_DIR:-/etc/systemd/network}"
CLOUD_CFG_DIR="${CLOUD_CFG_DIR:-/etc/cloud/cloud.cfg.d}"
SBIN_DIR="${SBIN_DIR:-/usr/local/sbin}"
UNIT_DIR="${UNIT_DIR:-/etc/systemd/system}"
OLD_PRIMARY="${NET_DIR}/05-cilium-eni-primary.network"
SECONDARY="${NET_DIR}/06-cilium-eni-unmanaged.network"
NO_HOTPLUG="${CLOUD_CFG_DIR}/90-easydblab-no-network-hotplug.cfg"
HELPER="${SBIN_DIR}/easydblab-primary-nic"
UNIT="${UNIT_DIR}/easydblab-primary-nic.service"
WANTS_DIR="${UNIT_DIR}/systemd-networkd.service.wants"

sudo mkdir -p "${NET_DIR}" "${CLOUD_CFG_DIR}" "${SBIN_DIR}" "${UNIT_DIR}" "${WANTS_DIR}"

# An earlier image matched the primary by Name=ens5; the boot helper replaces that file.
sudo rm -f "${OLD_PRIMARY}"

# Every ENA interface the helper did not claim as the primary (a hotplugged ENI, under its pre- or
# post-rename name): left Unmanaged so Cilium owns it. The primary never reaches this file because
# the helper's 05- file matches it first.
sudo tee "${SECONDARY}" >/dev/null <<'EOF2'
[Match]
Driver=ena

[Link]
Unmanaged=yes
EOF2

# cloud-init: render the network config on first boot and on reboot, never on a NIC hotplug.
sudo tee "${NO_HOTPLUG}" >/dev/null <<'EOF2'
# easy-db-lab: Cilium attaches ENIs at runtime; cloud-init must not re-render netplan for them.
updates:
  network:
    when: ['boot-new-instance', 'boot']
EOF2

# The boot helper: writes the 05- file that keeps the primary ENI OS-managed, matched by MAC.
sudo tee "${HELPER}" >/dev/null <<'EOF2'
#!/bin/bash
# easydblab-primary-nic: writes the systemd-networkd file that keeps the primary ENI OS-managed
# (DHCP), matched by MAC, so the 06- Driver=ena catch-all leaves only Cilium's ENIs Unmanaged.
# Installed by packer/base/install/configure_cilium_eni_networkd.sh; see its header for why.
set -uo pipefail

INSTANCE_DATA="${INSTANCE_DATA:-/run/cloud-init/instance-data.json}"
SYS_NET="${SYS_NET:-/sys/class/net}"
PRIMARY_MAC_FILE="${PRIMARY_MAC_FILE:-/var/lib/easydblab/primary-mac}"
OUT="${OUT:-/run/systemd/network/05-easydblab-primary.network}"

# The MAC of each ENA interface present, one per line.
ena_macs() {
  local dev driver
  for dev in "${SYS_NET}"/*; do
    [ -e "${dev}/device/driver" ] || continue
    driver="$(basename "$(readlink -f "${dev}/device/driver")")"
    [ "${driver}" = ena ] && tr 'A-F' 'a-f' < "${dev}/address"
  done
}

# 1. cloud-init's cached EC2 metadata: the MAC with device-number 0 on network card 0.
mac=""
found_by="metadata"
if [ -r "${INSTANCE_DATA}" ]; then
  mac="$(python3 - "${INSTANCE_DATA}" <<'PY' 2>/dev/null
import json, sys
data = json.load(open(sys.argv[1]))
# cloud-init 26.1 on EC2 writes ds["meta-data"]; accept the older "meta_data" spelling too.
ds = data.get("ds", {})
meta = ds.get("meta-data") or ds.get("meta_data") or {}
macs = meta.get("network", {}).get("interfaces", {}).get("macs", {})
for mac, info in macs.items():
    if str(info.get("device-number")) == "0" and str(info.get("network-card", "0")) == "0":
        print(mac.lower())
        break
PY
)"
fi

# 2. The MAC saved on an earlier boot, if that interface is still present.
if [ -z "${mac}" ] && [ -r "${PRIMARY_MAC_FILE}" ]; then
  saved="$(tr 'A-F' 'a-f' < "${PRIMARY_MAC_FILE}")"
  present="$(ena_macs)"  # not piped into grep -q: with pipefail, its early exit fails the pipe
  if printf '%s\n' "${present}" | grep -Fqx "${saved}"; then
    mac="${saved}"
    found_by="saved MAC"
  fi
fi

# 3. The only ENA interface present.  At first boot only the primary is attached.
if [ -z "${mac}" ]; then
  candidates="$(ena_macs)"
  if [ -n "${candidates}" ] && [ "$(printf '%s\n' "${candidates}" | wc -l)" -eq 1 ]; then
    mac="${candidates}"
    found_by="only ENA interface"
  fi
fi

if [ -z "${mac}" ]; then
  echo "easydblab-primary-nic: cannot tell which ENA interface is the primary; wrote no ${OUT}" >&2
  exit 1
fi

mkdir -p "$(dirname "${OUT}")" "$(dirname "${PRIMARY_MAC_FILE}")"
cat > "${OUT}" <<EOF
# Written at boot by easydblab-primary-nic (${found_by}): the primary ENI, OS-managed via DHCP.
[Match]
MACAddress=${mac}

[Network]
DHCP=ipv4
EOF
echo "${mac}" > "${PRIMARY_MAC_FILE}"
echo "easydblab-primary-nic: primary ENI ${mac} (${found_by}) -> ${OUT}"
EOF2

# The unit: after cloud-init's local stage has cached the metadata, before networkd reads its files.
sudo tee "${UNIT}" >/dev/null <<'EOF2'
[Unit]
Description=easy-db-lab: keep the primary ENI OS-managed, matched by MAC
DefaultDependencies=no
After=cloud-init-local.service
Before=network-pre.target systemd-networkd.service
Wants=network-pre.target

[Service]
Type=oneshot
RemainAfterExit=yes
ExecStart=/usr/local/sbin/easydblab-primary-nic
EOF2

sudo chmod 0644 "${SECONDARY}" "${NO_HOTPLUG}" "${UNIT}"
sudo chmod 0755 "${HELPER}"
# systemd-networkd pulls the unit in.  A symlink, not `systemctl enable`, so this also works where
# systemd is not running, such as the packer test container.
sudo ln -sfn ../easydblab-primary-nic.service "${WANTS_DIR}/easydblab-primary-nic.service"

# Self-verify: fail the build if a file is missing or does not carry the load-bearing directive.
# Keeps the packer script test (./gradlew testPackerBase) meaningful, since the harness only checks
# the exit code. configure_cilium_eni_networkd.test.sh also runs the helper itself.
grep -q '^Driver=ena$' "${SECONDARY}"
grep -q '^Unmanaged=yes$' "${SECONDARY}"
grep -q "^    when: \['boot-new-instance', 'boot'\]$" "${NO_HOTPLUG}"
if grep -q 'hotplug' "${NO_HOTPLUG}"; then
    echo "ERROR: 'hotplug' must not appear in ${NO_HOTPLUG}"
    exit 1
fi
if grep -rq '^Name=' "${NET_DIR}"; then
    echo "ERROR: a file in ${NET_DIR} matches an interface by name; the primary's name differs by instance type"
    exit 1
fi
grep -q '^Before=network-pre.target systemd-networkd.service$' "${UNIT}"
grep -q '^ExecStart=/usr/local/sbin/easydblab-primary-nic$' "${UNIT}"
test -x "${HELPER}"
test -L "${WANTS_DIR}/easydblab-primary-nic.service"

echo "✓ wrote ${SECONDARY} (other ENA links Unmanaged), ${NO_HOTPLUG} (no cloud-init hotplug)"
echo "✓ installed ${HELPER} and ${UNIT} (primary ENI matched by MAC at boot)"
echo "✓ configure_cilium_eni_networkd.sh completed successfully"
