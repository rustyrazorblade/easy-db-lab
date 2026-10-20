#!/usr/bin/env bash
#
# Unit tests for configure_cilium_eni_networkd.sh and the boot helper it installs,
# easydblab-primary-nic.
#
# The configure script must install the 06- catch-all that leaves every ENA interface Unmanaged,
# the cloud-init no-hotplug drop-in, the helper, and a unit that runs the helper after cloud-init's
# local stage and before systemd-networkd.  It must not match the primary interface by name:
# i7ie.2xlarge names it enp39s0, not ens5.
#
# The helper must write a 05- file that matches the primary ENI by MAC, found from (1) cloud-init's
# cached EC2 metadata (device-number 0), (2) the MAC it saved on an earlier boot, if that interface
# is still present, or (3) the only ENA interface present.  With none of these it writes nothing.
#
# sudo is stubbed on PATH, and every path points at a sandbox, so this needs no root, no network,
# no systemd and no Docker.
#
# Run directly:  ./configure_cilium_eni_networkd.test.sh
# Or via gradle: ./gradlew testBaseCiliumEniNetworkd

set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPT="${SCRIPT_DIR}/configure_cilium_eni_networkd.sh"

SANDBOX="$(mktemp -d)"
trap 'rm -rf "$SANDBOX"' EXIT

BIN="${SANDBOX}/bin"
mkdir -p "$BIN"
cat >"${BIN}/sudo" <<'SHIM'
#!/bin/bash
exec "$@"
SHIM
chmod +x "${BIN}/sudo"

tests_run=0
tests_failed=0

pass() {
  tests_run=$((tests_run + 1))
  echo "ok   - $1"
}

fail() {
  tests_run=$((tests_run + 1))
  tests_failed=$((tests_failed + 1))
  echo "FAIL - $1"
}

check() {
  local name="$1"
  shift
  if "$@"; then pass "$name"; else fail "$name"; fi
}

# Runs the configure script with every output directory in <root>.
configure() {
  local root="$1"
  mkdir -p "$root"
  PATH="${BIN}:${PATH}" \
    NET_DIR="${root}/etc/systemd/network" \
    CLOUD_CFG_DIR="${root}/etc/cloud/cloud.cfg.d" \
    SBIN_DIR="${root}/usr/local/sbin" \
    UNIT_DIR="${root}/etc/systemd/system" \
    bash "$SCRIPT" >"${root}/configure.log" 2>&1
}

# Adds a fake network interface to <sys-net>: add_iface <sys-net> <name> <mac> <driver>.
add_iface() {
  local sys_net="$1" name="$2" mac="$3" driver="$4"
  mkdir -p "${sys_net}/${name}/device" "${SANDBOX}/drivers/${driver}"
  echo "$mac" >"${sys_net}/${name}/address"
  ln -sfn "${SANDBOX}/drivers/${driver}" "${sys_net}/${name}/device/driver"
}

# Writes an instance-data.json with one MAC per "<mac>:<device-number>" argument, in the shape
# cloud-init 26.1 writes on EC2: ds["meta-data"].network.interfaces.macs.  META_KEY changes the
# "meta-data" key, to test the older "meta_data" spelling.
write_instance_data() {
  local file="$1"
  shift
  META_KEY="${META_KEY:-meta-data}" python3 - "$file" "$@" <<'PY'
import json, os, sys
macs = {}
for arg in sys.argv[2:]:
    mac, number = arg.rsplit(":", 1)
    macs[mac] = {"device-number": number, "network-card": "0", "mac": mac, "interface-id": "eni-0"}
data = {"ds": {"_doc": "", "dynamic": {}, os.environ["META_KEY"]: {"network": {"interfaces": {"macs": macs}}}}}
json.dump(data, open(sys.argv[1], "w"))
PY
}

# Runs the installed helper in <root> against <sys-net> and <instance-data>, and returns its status.
run_helper() {
  local root="$1" sys_net="$2" instance_data="$3"
  SYS_NET="$sys_net" \
    INSTANCE_DATA="$instance_data" \
    PRIMARY_MAC_FILE="${root}/var/lib/easydblab/primary-mac" \
    OUT="${root}/run/systemd/network/05-easydblab-primary.network" \
    bash "${root}/usr/local/sbin/easydblab-primary-nic" >"${root}/helper.log" 2>&1
}

primary_file() { echo "$1/run/systemd/network/05-easydblab-primary.network"; }

has_line() { grep -Fqx -- "$2" "$1"; }

# ---- configure ---------------------------------------------------------------------------------
ROOT="${SANDBOX}/configure"
if configure "$ROOT"; then pass "configure exits 0"; else fail "configure exits 0: $(tail -n 3 "${ROOT}/configure.log")"; fi

NET="${ROOT}/etc/systemd/network"
check "06- file leaves every ENA interface Unmanaged" \
  bash -c "grep -qx 'Driver=ena' '${NET}/06-cilium-eni-unmanaged.network' && grep -qx 'Unmanaged=yes' '${NET}/06-cilium-eni-unmanaged.network'"
check "no networkd file matches the primary interface by name" \
  bash -c "! grep -rq '^Name=' '${NET}'"
check "the old 05- file that matched ens5 is gone" test ! -e "${NET}/05-cilium-eni-primary.network"
check "cloud-init renders the network config at boot only, never on hotplug" \
  bash -c "grep -qx \"    when: \\['boot-new-instance', 'boot'\\]\" '${ROOT}/etc/cloud/cloud.cfg.d/90-easydblab-no-network-hotplug.cfg'"
check "the helper is installed and executable" test -x "${ROOT}/usr/local/sbin/easydblab-primary-nic"

UNIT="${ROOT}/etc/systemd/system/easydblab-primary-nic.service"
check "the unit runs after cloud-init's local stage" has_line "$UNIT" "After=cloud-init-local.service"
check "the unit runs before systemd-networkd" has_line "$UNIT" "Before=network-pre.target systemd-networkd.service"
check "the unit starts the helper" has_line "$UNIT" "ExecStart=/usr/local/sbin/easydblab-primary-nic"
check "systemd-networkd pulls the unit in" \
  test -L "${ROOT}/etc/systemd/system/systemd-networkd.service.wants/easydblab-primary-nic.service"
check "the generated 05- file sorts before 06- and cloud-init's 10-netplan- files" \
  bash -c "[[ '05-easydblab-primary.network' < '06-cilium-eni-unmanaged.network' && '05-easydblab-primary.network' < '10-netplan-ens5.network' ]]"
check "configure leaves no saved primary MAC in the image" test ! -e "${ROOT}/var/lib/easydblab/primary-mac"

# ---- helper: from cloud-init's metadata --------------------------------------------------------
SYS="${SANDBOX}/sys-metadata"
add_iface "$SYS" enp39s0 06:ff:d7:2b:ce:a7 ena
add_iface "$SYS" enp40s0 06:aa:00:00:00:02 ena
add_iface "$SYS" lo 00:00:00:00:00:00 none
DATA="${SANDBOX}/instance-data-metadata.json"
write_instance_data "$DATA" 06:aa:00:00:00:02:1 06:ff:d7:2b:ce:a7:0
if run_helper "$ROOT" "$SYS" "$DATA"; then pass "metadata: helper exits 0"; else fail "metadata: helper exits 0: $(cat "${ROOT}/helper.log")"; fi
F="$(primary_file "$ROOT")"
check "metadata: matches the MAC with device-number 0, under a non-ens5 name" has_line "$F" "MACAddress=06:ff:d7:2b:ce:a7"
check "metadata: the primary gets DHCP" has_line "$F" "DHCP=ipv4"
check "metadata: the file has a [Match] section" has_line "$F" "[Match]"
check "metadata: saves the primary MAC for a later boot" has_line "${ROOT}/var/lib/easydblab/primary-mac" "06:ff:d7:2b:ce:a7"

# ---- helper: from the saved MAC, on a reboot with Cilium's ENI attached -------------------------
rm -f "$F"
if run_helper "$ROOT" "$SYS" "${SANDBOX}/missing.json"; then pass "saved MAC: helper exits 0"; else fail "saved MAC: helper exits 0: $(cat "${ROOT}/helper.log")"; fi
check "saved MAC: two ENA interfaces, no metadata, uses the saved MAC" has_line "$F" "MACAddress=06:ff:d7:2b:ce:a7"

# ---- helper: from the only ENA interface present -------------------------------------------------
ROOT2="${SANDBOX}/configure2"
configure "$ROOT2"
mkdir -p "${ROOT2}/var/lib/easydblab"
echo "0a:00:00:00:00:99" >"${ROOT2}/var/lib/easydblab/primary-mac"  # a MAC that is not on this host
SYS2="${SANDBOX}/sys-single"
add_iface "$SYS2" enp39s0 06:11:22:33:44:55 ena
add_iface "$SYS2" lo 00:00:00:00:00:00 none
add_iface "$SYS2" cilium_host 0a:0b:0c:0d:0e:0f veth
if run_helper "$ROOT2" "$SYS2" "${SANDBOX}/missing.json"; then pass "single ENA: helper exits 0"; else fail "single ENA: helper exits 0: $(cat "${ROOT2}/helper.log")"; fi
F2="$(primary_file "$ROOT2")"
check "single ENA: ignores a saved MAC that is not on this host, and non-ENA links" has_line "$F2" "MACAddress=06:11:22:33:44:55"

# ---- helper: refuses to guess ----------------------------------------------------------------------
ROOT3="${SANDBOX}/configure3"
configure "$ROOT3"
SYS3="${SANDBOX}/sys-ambiguous"
add_iface "$SYS3" ens5 06:00:00:00:00:01 ena
add_iface "$SYS3" ens6 06:00:00:00:00:02 ena
if run_helper "$ROOT3" "$SYS3" "${SANDBOX}/missing.json"; then
  fail "ambiguous: helper exits non-zero"
else
  pass "ambiguous: helper exits non-zero"
fi
check "ambiguous: writes no 05- file" test ! -e "$(primary_file "$ROOT3")"
check "ambiguous: says why" grep -q "cannot tell which ENA interface is the primary" "${ROOT3}/helper.log"

# ---- helper: metadata wins over a stale saved MAC -----------------------------------------------
mkdir -p "${ROOT3}/var/lib/easydblab"
echo "06:00:00:00:00:02" >"${ROOT3}/var/lib/easydblab/primary-mac"
DATA3="${SANDBOX}/instance-data-ambiguous.json"
write_instance_data "$DATA3" 06:00:00:00:00:01:0 06:00:00:00:00:02:1
run_helper "$ROOT3" "$SYS3" "$DATA3"
check "metadata wins over a saved MAC" has_line "$(primary_file "$ROOT3")" "MACAddress=06:00:00:00:00:01"

# ---- helper: the older meta_data spelling ----------------------------------------------------------
rm -f "$(primary_file "$ROOT3")" "${ROOT3}/var/lib/easydblab/primary-mac"
DATA4="${SANDBOX}/instance-data-underscore.json"
META_KEY=meta_data write_instance_data "$DATA4" 06:00:00:00:00:02:0 06:00:00:00:00:01:1
run_helper "$ROOT3" "$SYS3" "$DATA4"
check "metadata under the older meta_data key also works" has_line "$(primary_file "$ROOT3")" "MACAddress=06:00:00:00:00:02"
check "the 05- file names the metadata as its source" grep -q "(metadata)" "$(primary_file "$ROOT3")"

echo
echo "${tests_run} tests, ${tests_failed} failed"
[ "$tests_failed" -eq 0 ]
