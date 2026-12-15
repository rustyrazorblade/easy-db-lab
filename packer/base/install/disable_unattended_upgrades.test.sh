#!/usr/bin/env bash
#
# Round-trip test: disable_unattended_upgrades.sh writes into a sandbox and records what it asks of
# systemctl, debconf and snap; verify_no_auto_upgrades.sh must then pass on that result. Also checks
# the pieces on their own, and that the script stops when systemctl fails (no `|| true`).
#
# sudo, systemctl, debconf-set-selections, apt-config and snap are stubbed on PATH and the config
# dirs point at a sandbox, so this needs no root, no network and no Docker. Real systemd, apt and
# snapd behaviour is proven by the bake's verify step and the QA cluster.
#
# Run directly:  ./disable_unattended_upgrades.test.sh
# Or via gradle: ./gradlew testBaseNoAutoUpgrades

set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DISABLE="${SCRIPT_DIR}/disable_unattended_upgrades.sh"
VERIFY="${SCRIPT_DIR}/verify_no_auto_upgrades.sh"

SANDBOX="$(mktemp -d)"
trap 'rm -rf "$SANDBOX"' EXIT

BIN="${SANDBOX}/bin"
STATE="${SANDBOX}/state"
mkdir -p "$BIN"
cat >"${BIN}/sudo" <<'SHIM'
#!/bin/bash
exec "$@"
SHIM
# mask records "masked" for each unit; is-enabled reports it, or "enabled" for a unit never masked.
# STUB_SYSTEMCTL_FAIL=1 makes mask fail.
cat >"${BIN}/systemctl" <<'SHIM'
#!/bin/bash
case "$1" in
  mask)
    [[ "${STUB_SYSTEMCTL_FAIL:-0}" != "1" ]] || exit 1
    shift
    for arg in "$@"; do [[ "$arg" == --* ]] || echo masked >"${STATE}/unit-${arg}"; done ;;
  is-enabled) cat "${STATE}/unit-$2" 2>/dev/null || echo enabled ;;
  *) exit 2 ;;
esac
SHIM
cat >"${BIN}/debconf-set-selections" <<'SHIM'
#!/bin/bash
cat >>"${STATE}/debconf"
SHIM
cat >"${BIN}/snap" <<'SHIM'
#!/bin/bash
case "$*" in
  "refresh --hold") echo held >"${STATE}/snap" ;;
  "refresh --time") echo "timer: 00:00~24:00/4"; [[ ! -f "${STATE}/snap" ]] || echo "hold: 2126-12-14T00:00:00Z" ;;
esac
SHIM
cat >"${BIN}/apt-config" <<'SHIM'
#!/bin/bash
key="${3#APT::Periodic::}"
v="$(sed -nE "s/^APT::Periodic::${key}[[:space:]]+\"([^\"]*)\";/\1/p" "${APT_CONF_DIR}/20auto-upgrades" 2>/dev/null | tail -1)"
[[ -z "$v" ]] || echo "value='${v}'"
SHIM
chmod +x "${BIN}"/*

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

fresh() {
  rm -rf "$STATE" "${SANDBOX}/apt" "${SANDBOX}/nr"
  mkdir -p "$STATE"
  # A stock image: needrestart's main file has its restart line commented out.
  printf "# \$nrconf{restart} = 'i';\n" >"${SANDBOX}/needrestart.conf"
}

# Runs $1 with the sandbox environment; sets OUT and RC.
run() {
  OUT="$(PATH="${BIN}:${PATH}" STATE="$STATE" APT_CONF_DIR="${SANDBOX}/apt" NEEDRESTART_CONF_DIR="${SANDBOX}/nr" \
    NEEDRESTART_MAIN_CONF="${SANDBOX}/needrestart.conf" bash "$1" 2>&1)"
  RC=$?
}

fresh
run "$VERIFY"
if [[ "$RC" -ne 0 ]]; then pass "verify fails on an image nothing was disabled on"; else fail "verify fails on an untouched image (out=$OUT)"; fi

fresh
run "$DISABLE"
if [[ "$RC" -eq 0 ]]; then pass "disable succeeds"; else fail "disable succeeds (rc=$RC out=$OUT)"; fi
run "$VERIFY"
if [[ "$RC" -eq 0 ]]; then pass "verify passes on what disable wrote"; else fail "verify passes on what disable wrote (rc=$RC out=$OUT)"; fi

if grep -q 'enable_auto_updates boolean false' "${STATE}/debconf" 2>/dev/null; then pass "debconf answer is false"; else fail "debconf answer is false"; fi
if grep -qx masked "${STATE}/unit-unattended-upgrades.service" 2>/dev/null; then pass "unattended-upgrades.service is masked"; else fail "unattended-upgrades.service is masked"; fi

fresh
OUT="$(PATH="${BIN}:${PATH}" STATE="$STATE" STUB_SYSTEMCTL_FAIL=1 APT_CONF_DIR="${SANDBOX}/apt" NEEDRESTART_CONF_DIR="${SANDBOX}/nr" bash "$DISABLE" 2>&1)"
RC=$?
if [[ "$RC" -ne 0 && ! -e "${SANDBOX}/apt/20auto-upgrades" ]]; then pass "a failing systemctl mask stops the script"; else fail "a failing systemctl mask stops the script (rc=$RC)"; fi

echo "${tests_run} run, ${tests_failed} failed"
[[ "$tests_failed" -eq 0 ]]
