#!/usr/bin/env bash
# Stubs shared by verify_no_auto_upgrades.test.sh and disable_unattended_upgrades.test.sh, so the
# two cannot drift apart. Source it; it defines functions and runs nothing.

# `apt-config shell value APT::Periodic::<Key>` answers from the sandbox's 20auto-upgrades, in the
# form real apt-config prints (`value='0'`, nothing when unset). Writes the stub to $1/apt-config.
write_apt_config_stub() {
  cat >"$1/apt-config" <<'SHIM'
#!/bin/bash
key="${3#APT::Periodic::}"
v="$(sed -nE "s/^APT::Periodic::${key}[[:space:]]+\"([^\"]*)\";/\1/p" "${APT_CONF_DIR}/20auto-upgrades" 2>/dev/null | tail -1)"
[[ -z "$v" ]] || echo "value='${v}'"
SHIM
  chmod +x "$1/apt-config"
}

# The line a real `snap refresh --time` prints after `snap refresh --hold` (seen on a baked builder).
export SNAP_HOLD_LINE="hold: forever"
