#!/bin/sh
#
# Checks, before `start` applies anything, that this Temporal instance can run:
#
#   - The instance name is a valid Kubernetes name.  It is the helm release name and the prefix
#     of the NodePort Service names, and kit names may hold capitals and '_', which the API
#     server refuses.  Without this check, the manifest step fails after the values are written.
#   - No other Service holds one of the fixed NodePorts in temporal-nodeport.yaml.  Only one
#     Temporal instance can run at a time.  Without this check, a second instance fails in the
#     manifest step with a port allocation error that does not name the other instance.
#
# The collision check covers a second start of the same instance; this covers a different one.
#
# POSIX sh, with kubectl the only tool: it runs in the kit runner's bash, with the workspace
# kubectl wrapper first on PATH, and in the K3s image's busybox sh, where it is tested.
#
# Usage: preflight.sh [nodeport-manifest], run in the kit directory.  KIT_NAME is the instance.

set -eu

KIT_NAME="${KIT_NAME:?run this through easy-db-lab, which sets KIT_NAME}"
MANIFEST="${1:-temporal-nodeport.yaml}"

fail() {
  printf '%s\n' "$*" >&2
  exit 1
}

# --- Instance name ---------------------------------------------------------------------------

# A DNS-1035 label, as Service names need.  The longest name built on it, <name>-frontend-np,
# must fit in 63 characters.
SERVICE_SUFFIX="-frontend-np"
MAX_NAME_LENGTH=$((63 - ${#SERVICE_SUFFIX}))
case "${KIT_NAME}" in
  [a-z]*) ;;
  *) NAME_OK=no ;;
esac
case "${KIT_NAME}" in
  *[!a-z0-9-]* | *-) NAME_OK=no ;;
esac
[ "${#KIT_NAME}" -le "${MAX_NAME_LENGTH}" ] || NAME_OK=no
[ "${NAME_OK:-yes}" = yes ] ||
  fail "Kit instance name '${KIT_NAME}' is not a valid Kubernetes name: Temporal uses it as the helm release and Service names. Install the kit under a name of at most ${MAX_NAME_LENGTH} lower-case letters, digits and '-', that starts with a letter and ends with a letter or digit."

# --- NodePorts -------------------------------------------------------------------------------

# The nodePort values in the manifest, which is the one place they are set.
PORTS=""
while IFS= read -r line || [ -n "${line}" ]; do
  case "${line}" in
    *nodePort:*) PORTS="${PORTS} ${line##*nodePort:}" ;;
  esac
done < "${MANIFEST}"
# Word splitting drops the spaces the manifest lines carried.
# shellcheck disable=SC2086
set -- ${PORTS}
PORTS="$*"
[ -n "${PORTS}" ] || fail "${MANIFEST} sets no nodePort."

# One line per Service: <namespace>/<name>|<easydblab/kit label>|<nodePort> <nodePort> ...
SERVICES="$(kubectl get services --all-namespaces -o jsonpath='{range .items[*]}{.metadata.namespace}/{.metadata.name}{"|"}{.metadata.labels.easydblab/kit}{"|"}{range .spec.ports[*]}{.nodePort}{" "}{end}{"\n"}{end}')"

while IFS='|' read -r service kit ports; do
  [ -n "${service}" ] || continue
  # This instance's own Services, left by an earlier start, are reapplied, not a clash.
  [ "${kit}" != "${KIT_NAME}" ] || continue
  for port in ${PORTS}; do
    case " ${ports} " in
      *" ${port} "*)
        if [ -n "${kit}" ]; then
          fail "Kit instance '${KIT_NAME}' needs NodePort ${port}, which Service ${service} of kit instance '${kit}' already uses. The Temporal NodePorts are fixed, so only one instance runs at a time: stop '${kit}' first."
        fi
        fail "Kit instance '${KIT_NAME}' needs NodePort ${port}, which Service ${service} already uses. Delete that Service, or stop the workload that owns it, first."
        ;;
    esac
  done
done <<EOF
${SERVICES}
EOF

echo "Instance name '${KIT_NAME}' and NodePorts ${PORTS} are free."
