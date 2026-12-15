#!/usr/bin/env bash
#
# Unit tests for verify_no_auto_upgrades.sh: it passes when both apt timers are masked, the
# 20auto-upgrades values are 0 and a needrestart drop-in lists only, and each missing piece fails
# with a message that names it.
#
# systemctl is stubbed on PATH and the two config dirs point at a sandbox, so this needs no root,
# no network and no Docker.
#
# Run directly:  ./verify_no_auto_upgrades.test.sh
# Or via gradle: ./gradlew testBaseNoAutoUpgrades

set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPT="${SCRIPT_DIR}/verify_no_auto_upgrades.sh"

SANDBOX="$(mktemp -d)"
trap 'rm -rf "$SANDBOX"' EXIT

BIN="${SANDBOX}/bin"
mkdir -p "$BIN"
# is-enabled answers from STUB_STATE_<timer with - and . as _>, default "masked".
cat >"${BIN}/systemctl" <<'SHIM'
#!/bin/bash
[[ "$1" == "is-enabled" ]] || exit 2
var="STUB_STATE_$(tr '.-' '__' <<<"$2")"
echo "${!var:-masked}"
SHIM
chmod +x "${BIN}/systemctl"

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

# Writes a good sandbox, then runs the script; prints its output and sets RC.
run_script() {
  APT_CONF_DIR="${SANDBOX}/apt"
  NEEDRESTART_CONF_DIR="${SANDBOX}/nr"
  OUT="$(PATH="${BIN}:${PATH}" APT_CONF_DIR="$APT_CONF_DIR" NEEDRESTART_CONF_DIR="$NEEDRESTART_CONF_DIR" bash "$SCRIPT" 2>&1)"
  RC=$?
}

good_sandbox() {
  rm -rf "${SANDBOX}/apt" "${SANDBOX}/nr"
  mkdir -p "${SANDBOX}/apt" "${SANDBOX}/nr"
  printf 'APT::Periodic::Update-Package-Lists "0";\nAPT::Periodic::Unattended-Upgrade "0";\n' >"${SANDBOX}/apt/20auto-upgrades"
  printf "\$nrconf{restart} = 'l';\n" >"${SANDBOX}/nr/50-edl-list-only.conf"
  unset STUB_STATE_apt_daily_timer STUB_STATE_apt_daily_upgrade_timer STUB_STATE_unattended_upgrades_service
}

expect_fail() {
  local name="$1" needle="$2"
  run_script
  if [[ "$RC" -ne 0 && "$OUT" == *"$needle"* ]]; then pass "$name"; else fail "$name (rc=$RC out=$OUT)"; fi
}

good_sandbox
run_script
if [[ "$RC" -eq 0 ]]; then pass "a good image passes"; else fail "a good image passes (rc=$RC out=$OUT)"; fi

good_sandbox; export STUB_STATE_apt_daily_timer=enabled
expect_fail "apt-daily.timer enabled fails" "apt-daily.timer is not masked"

good_sandbox; export STUB_STATE_apt_daily_upgrade_timer=disabled
expect_fail "apt-daily-upgrade.timer disabled (not masked) fails" "apt-daily-upgrade.timer is not masked"

good_sandbox; export STUB_STATE_unattended_upgrades_service=enabled
expect_fail "unattended-upgrades.service enabled fails" "unattended-upgrades.service is not disabled"

good_sandbox; rm "${SANDBOX}/apt/20auto-upgrades"
expect_fail "a missing 20auto-upgrades fails" "20auto-upgrades is missing"

good_sandbox; sed -i.bak 's/Unattended-Upgrade "0"/Unattended-Upgrade "1"/' "${SANDBOX}/apt/20auto-upgrades"
expect_fail "Unattended-Upgrade 1 fails" "APT::Periodic::Unattended-Upgrade"

good_sandbox; sed -i.bak 's/Update-Package-Lists "0"/Update-Package-Lists "1"/' "${SANDBOX}/apt/20auto-upgrades"
expect_fail "Update-Package-Lists 1 fails" "APT::Periodic::Update-Package-Lists"

good_sandbox; rm "${SANDBOX}/nr/50-edl-list-only.conf"
expect_fail "no needrestart drop-in fails" "50-edl-list-only.conf is missing"

good_sandbox; printf "\$nrconf{restart} = 'a';\n" >"${SANDBOX}/nr/50-edl-list-only.conf"
expect_fail "needrestart set to automatic fails" "50-edl-list-only.conf is missing"

echo "${tests_run} run, ${tests_failed} failed"
[[ "$tests_failed" -eq 0 ]]
