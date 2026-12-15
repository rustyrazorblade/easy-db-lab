#!/usr/bin/env bash
#
# Unit tests for verify_no_auto_upgrades.sh: it passes when the two apt timers and
# unattended-upgrades.service are masked, the 20auto-upgrades values (file and effective) are 0,
# needrestart only lists and snap refresh is held, and each missing piece fails with a message that
# names it.
#
# systemctl, apt-config and snap are stubbed on PATH and the config dirs point at a sandbox, so this
# needs no root, no network and no Docker.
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
# is-enabled answers from STUB_STATE_<unit with - and . as _>, default "masked".
cat >"${BIN}/systemctl" <<'SHIM'
#!/bin/bash
[[ "$1" == "is-enabled" ]] || exit 2
var="STUB_STATE_$(tr '.-' '__' <<<"$2")"
echo "${!var:-masked}"
SHIM
# `apt-config shell value APT::Periodic::<Key>` answers from the sandbox's 20auto-upgrades.
cat >"${BIN}/apt-config" <<'SHIM'
#!/bin/bash
key="${3#APT::Periodic::}"
v="$(sed -nE "s/^APT::Periodic::${key}[[:space:]]+\"([^\"]*)\";/\1/p" "${APT_CONF_DIR}/20auto-upgrades" 2>/dev/null | tail -1)"
[[ -z "$v" ]] || echo "value='${v}'"
SHIM
# `snap refresh --time` prints a hold line unless STUB_SNAP_HOLD=no.
cat >"${BIN}/snap" <<'SHIM'
#!/bin/bash
echo "timer: 00:00~24:00/4"
[[ "${STUB_SNAP_HOLD:-yes}" == "no" ]] || echo "hold: 2126-12-14T00:00:00Z"
SHIM
chmod +x "${BIN}/systemctl" "${BIN}/apt-config" "${BIN}/snap"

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

# Runs the script against the sandbox; sets OUT and RC.
run_script() {
  APT_CONF_DIR="${SANDBOX}/apt"
  OUT="$(PATH="${BIN}:${PATH}" APT_CONF_DIR="$APT_CONF_DIR" NEEDRESTART_CONF_DIR="${SANDBOX}/nr" \
    NEEDRESTART_MAIN_CONF="${SANDBOX}/needrestart.conf" bash "$SCRIPT" 2>&1)"
  RC=$?
}

good_sandbox() {
  rm -rf "${SANDBOX}/apt" "${SANDBOX}/nr" "${SANDBOX}/needrestart.conf"
  mkdir -p "${SANDBOX}/apt" "${SANDBOX}/nr"
  printf 'APT::Periodic::Update-Package-Lists "0";\nAPT::Periodic::Unattended-Upgrade "0";\n' >"${SANDBOX}/apt/20auto-upgrades"
  printf "\$nrconf{restart} = 'l';\n" >"${SANDBOX}/nr/50-edl-list-only.conf"
  # The stock main file has its restart line commented out.
  printf "# \$nrconf{restart} = 'i';\n" >"${SANDBOX}/needrestart.conf"
  unset STUB_STATE_apt_daily_timer STUB_STATE_apt_daily_upgrade_timer STUB_STATE_unattended_upgrades_service STUB_SNAP_HOLD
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

good_sandbox; export STUB_STATE_unattended_upgrades_service=disabled
expect_fail "unattended-upgrades.service disabled (not masked) fails" "unattended-upgrades.service is not masked"

good_sandbox; rm "${SANDBOX}/apt/20auto-upgrades"
expect_fail "a missing 20auto-upgrades fails" "20auto-upgrades is missing"

good_sandbox; sed -i.bak 's/Unattended-Upgrade "0"/Unattended-Upgrade "1"/' "${SANDBOX}/apt/20auto-upgrades"
expect_fail "Unattended-Upgrade 1 fails" "APT::Periodic::Unattended-Upgrade"

good_sandbox; sed -i.bak 's/Update-Package-Lists "0"/Update-Package-Lists "1"/' "${SANDBOX}/apt/20auto-upgrades"
expect_fail "Update-Package-Lists 1 fails" "APT::Periodic::Update-Package-Lists"

good_sandbox; rm "${SANDBOX}/nr/50-edl-list-only.conf"
expect_fail "no needrestart drop-in fails as missing" "50-edl-list-only.conf is missing"

good_sandbox; printf "\$nrconf{restart} = 'a';\n" >"${SANDBOX}/nr/50-edl-list-only.conf"
expect_fail "drop-in set to automatic fails as not setting l" "does not set \$nrconf{restart} = 'l': \$nrconf{restart} = 'a';"

good_sandbox; printf "\$nrconf{restart} = 'a';\n" >"${SANDBOX}/nr/99-later.conf"
expect_fail "a later conf.d file that restarts names itself" "99-later.conf sets needrestart to restart services"

good_sandbox; printf "\$nrconf{restart} = 'i';\n" >"${SANDBOX}/needrestart.conf"
expect_fail "the main needrestart.conf restarting names itself" "needrestart.conf sets needrestart to restart services"

good_sandbox; export STUB_SNAP_HOLD=no
expect_fail "snap refresh not held fails" "snap auto-refresh is not held"

echo "${tests_run} run, ${tests_failed} failed"
[[ "$tests_failed" -eq 0 ]]
