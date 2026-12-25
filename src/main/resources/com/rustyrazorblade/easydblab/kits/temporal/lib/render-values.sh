#!/usr/bin/env bash
#
# Writes values.generated.yaml, the helm values for this Temporal instance, from values/base.yaml
# and the store fragments in values/. Which fragment fills the default (persistence) store and
# which fills the visibility store depends on which kit-ref vars resolved for --target and
# --visibility, and kit.yaml has no conditional, so this script chooses.
#
# It runs in the kit directory, on the operator's machine, before helm. It needs no cluster
# access. Every failure happens before anything is written, and it removes an earlier
# values.generated.yaml first, so a failed start never leaves a values file for helm.
#
# Kit scripts can run under the macOS bash 3.2: no associative arrays, no mapfile, no ${v,,}.

set -euo pipefail
. "${EDL_KIT_LIB:?run this through easy-db-lab, which sets EDL_KIT_LIB}"

OUT="values.generated.yaml"
rm -f "${OUT}" "${OUT}.tmp"

KIT_NAME="${KIT_NAME:?}"
TARGET="${TARGET:-}"
VISIBILITY="${VISIBILITY:-}"
PERSISTENCE="${PERSISTENCE:-auto}"
# Unset means the default; an empty value is refused below, not replaced.
HISTORY_SHARDS="${HISTORY_SHARDS-512}"
TARGET_CQL_HOSTS="${TARGET_CQL_HOSTS:-}"
TARGET_CQL_PORT="${TARGET_CQL_PORT:-}"
TARGET_CQL_DATACENTER="${TARGET_CQL_DATACENTER:-}"
TARGET_PG_HOST="${TARGET_PG_HOST:-}"
TARGET_PG_PORT="${TARGET_PG_PORT:-}"
TARGET_PG_USER="${TARGET_PG_USER:-}"
VISIBILITY_PG_HOST="${VISIBILITY_PG_HOST:-}"
VISIBILITY_PG_PORT="${VISIBILITY_PG_PORT:-}"
VISIBILITY_PG_USER="${VISIBILITY_PG_USER:-}"
VISIBILITY_OPENSEARCH_URL="${VISIBILITY_OPENSEARCH_URL:-}"
VISIBILITY_OPENSEARCH_SIGNING="${VISIBILITY_OPENSEARCH_SIGNING:-}"
VISIBILITY_OPENSEARCH_REGION="${VISIBILITY_OPENSEARCH_REGION:-}"

# The built-in Cassandra on the db nodes, which the CLI resolves itself (not a kit).
BUILTIN_CASSANDRA="cassandra"
# The most replicas Temporal's keyspace gets, and the most contact points a kit CQL target gets.
MAX_REPLICAS=3

# --- Mode rules ------------------------------------------------------------------------------

case "${PERSISTENCE}" in
  auto | cql | sql) ;;
  *) edl_fail "--persistence '${PERSISTENCE}' is not valid; use auto, cql or sql." ;;
esac

case "${HISTORY_SHARDS}" in
  '' | *[!0-9]* | 0*) edl_fail "--history-shards '${HISTORY_SHARDS}' is not valid; use a positive whole number." ;;
esac

case "${PERSISTENCE}" in
  cql)
    [ -n "${TARGET_CQL_HOSTS}" ] || edl_fail "--persistence cql needs a target with a cql endpoint; --target ${TARGET} has none."
    MODE="cql"
    ;;
  sql)
    [ -n "${TARGET_PG_HOST}" ] || edl_fail "--persistence sql needs a target with a postgresql endpoint; --target ${TARGET} has none."
    MODE="sql"
    ;;
  auto)
    if [ -n "${TARGET_CQL_HOSTS}" ]; then
      MODE="cql"
    elif [ -n "${TARGET_PG_HOST}" ]; then
      MODE="sql"
    else
      edl_fail "--target ${TARGET} serves neither cql nor postgresql."
    fi
    ;;
esac

# Visibility, first match: an OpenSearch visibility kit or domain, a PostgreSQL visibility kit,
# then the target's own PostgreSQL when persistence is SQL.
if [ -n "${VISIBILITY_OPENSEARCH_URL}" ]; then
  VIS_MODE="opensearch"
elif [ -n "${VISIBILITY_PG_HOST}" ]; then
  VIS_MODE="sql"
  VIS_PG_HOST="${VISIBILITY_PG_HOST}"
  VIS_PG_PORT="${VISIBILITY_PG_PORT}"
  VIS_PG_USER="${VISIBILITY_PG_USER}"
  VIS_PG_SOURCE="--visibility ${VISIBILITY}"
elif [ -n "${VISIBILITY}" ]; then
  edl_fail "--visibility ${VISIBILITY} serves neither opensearch nor postgresql."
elif [ "${MODE}" = "sql" ]; then
  VIS_MODE="sql"
  VIS_PG_HOST="${TARGET_PG_HOST}"
  VIS_PG_PORT="${TARGET_PG_PORT}"
  VIS_PG_USER="${TARGET_PG_USER}"
  VIS_PG_SOURCE="--target ${TARGET}"
else
  edl_fail "--visibility is required when --target is a CQL store (Temporal removed Cassandra visibility in Server v1.24)."
fi

# A PostgreSQL user comes only from the store kit's sql capability.
require_pg_user() {
  local user="$1" source="$2"
  [ -n "${user}" ] ||
    edl_fail "${source} has no PostgreSQL user: kit '${source#* }' declares no sql capability, which Temporal needs to log in."
}
if [ "${MODE}" = "sql" ]; then
  require_pg_user "${TARGET_PG_USER}" "--target ${TARGET}"
fi
if [ "${VIS_MODE}" = "sql" ]; then
  require_pg_user "${VIS_PG_USER}" "${VIS_PG_SOURCE}"
fi

# --- Store names -----------------------------------------------------------------------------

# Lowercase, with '-' as '_': OpenSearch refuses uppercase index names, and kit names may hold
# capitals. tr, not ${KIT_NAME,,}, which bash 3.2 lacks.
NAME="$(printf '%s' "${KIT_NAME}" | tr '[:upper:]-' '[:lower:]_')"
# Cassandra refuses a keyspace name over 48 characters; helm allows a longer release name.
MAX_KEYSPACE_LENGTH=48
if [ "${MODE}" = "cql" ] && [ "${#NAME}" -gt "${MAX_KEYSPACE_LENGTH}" ]; then
  edl_fail "Kit instance name '${KIT_NAME}' is too long for a CQL store: its keyspace '${NAME}' would exceed ${MAX_KEYSPACE_LENGTH} characters, the Cassandra limit. Install the kit under a shorter name."
fi

# --- Default store ---------------------------------------------------------------------------

# Flags that keep a line marked `#@if:<FLAG>`; a line whose flag is not listed is dropped. The
# flag names differ between fragments, so one list serves both stores.
FLAGS=" "

if [ "${MODE}" = "sql" ]; then
  DEFAULT_FRAGMENT="values/sql.yaml"
else
  DEFAULT_FRAGMENT="values/cassandra.yaml"
  # Replicas count every target host: the keyspace spans the whole ring.
  HOST_COUNT=1
  REMAINING="${TARGET_CQL_HOSTS}"
  while [[ "${REMAINING}" == *,* ]]; do
    HOST_COUNT=$((HOST_COUNT + 1))
    REMAINING="${REMAINING#*,}"
  done
  REPLICAS="${HOST_COUNT}"
  [ "${REPLICAS}" -le "${MAX_REPLICAS}" ] || REPLICAS="${MAX_REPLICAS}"

  if [ "${TARGET}" = "${BUILTIN_CASSANDRA}" ]; then
    # The db nodes serve 9042 themselves, so the driver may discover peers and dial each one.
    CONTACT_HOSTS="${TARGET_CQL_HOSTS}"
  else
    # A kit's CQL endpoint is a NodePort on every db node. Peer discovery would hand the driver
    # pod addresses the NodePort does not front, and with it off the driver opens a pool to every
    # listed host. The first three of the sorted list keep a contact point when one is down.
    FLAGS="${FLAGS}DISABLE_HOST_LOOKUP "
    CONTACT_HOSTS=""
    REMAINING="${TARGET_CQL_HOSTS},"
    TAKEN=0
    while [ "${TAKEN}" -lt "${MAX_REPLICAS}" ] && [ -n "${REMAINING}" ]; do
      CONTACT_HOSTS="${CONTACT_HOSTS:+${CONTACT_HOSTS},}${REMAINING%%,*}"
      REMAINING="${REMAINING#*,}"
      TAKEN=$((TAKEN + 1))
    done
  fi
  if [ -n "${TARGET_CQL_DATACENTER}" ]; then
    FLAGS="${FLAGS}CQL_DATACENTER "
  fi
fi

# --- Visibility store ------------------------------------------------------------------------

if [ "${VIS_MODE}" = "sql" ]; then
  VISIBILITY_FRAGMENT="values/sql.yaml"
else
  VISIBILITY_FRAGMENT="values/opensearch.yaml"
  # scheme://host[:port][/path]; a URL with no port uses the scheme's default.
  ES_SCHEME="${VISIBILITY_OPENSEARCH_URL%%://*}"
  [ "${ES_SCHEME}" != "${VISIBILITY_OPENSEARCH_URL}" ] ||
    edl_fail "--visibility ${VISIBILITY}: OpenSearch URL '${VISIBILITY_OPENSEARCH_URL}' has no scheme."
  case "${ES_SCHEME}" in
    http) ES_DEFAULT_PORT=80 ;;
    https) ES_DEFAULT_PORT=443 ;;
    *) edl_fail "--visibility ${VISIBILITY}: OpenSearch URL scheme '${ES_SCHEME}' is not http or https." ;;
  esac
  ES_HOST="${VISIBILITY_OPENSEARCH_URL#*://}"
  ES_HOST="${ES_HOST%%/*}"
  case "${ES_HOST}" in
    *:*) ;;
    *) ES_HOST="${ES_HOST}:${ES_DEFAULT_PORT}" ;;
  esac
  case "${VISIBILITY_OPENSEARCH_SIGNING}" in
    '') ;;
    aws-sigv4) FLAGS="${FLAGS}ES_SIGNING " ;;
    *) edl_fail "--visibility ${VISIBILITY}: request signing '${VISIBILITY_OPENSEARCH_SIGNING}' is not supported." ;;
  esac
fi

# --- Template filling ------------------------------------------------------------------------

# The token and value pairs in use: two arrays, as bash 3.2 has no associative ones. Each store
# sets its own before its fragment is written, so sql.yaml can serve both stores.
TOKENS=()
VALUES=()

# Sets the tokens of base.yaml.
use_base_tokens() {
  TOKENS=(__HISTORY_SHARDS__)
  VALUES=("${HISTORY_SHARDS}")
}

# Sets the tokens of the default store's fragment.
use_default_tokens() {
  if [ "${MODE}" = "sql" ]; then
    TOKENS=(__PG_HOST__ __PG_PORT__ __PG_USER__ __DATABASE__)
    VALUES=("${TARGET_PG_HOST}" "${TARGET_PG_PORT}" "${TARGET_PG_USER}" "${NAME}")
  else
    TOKENS=(__CQL_HOSTS__ __CQL_PORT__ __CQL_DATACENTER__ __REPLICATION_FACTOR__ __KEYSPACE__)
    VALUES=("${CONTACT_HOSTS}" "${TARGET_CQL_PORT}" "${TARGET_CQL_DATACENTER}" "${REPLICAS}" "${NAME}")
  fi
}

# Sets the tokens of the visibility store's fragment.
use_visibility_tokens() {
  if [ "${VIS_MODE}" = "sql" ]; then
    TOKENS=(__PG_HOST__ __PG_PORT__ __PG_USER__ __DATABASE__)
    VALUES=("${VIS_PG_HOST}" "${VIS_PG_PORT}" "${VIS_PG_USER}" "${NAME}_visibility")
  else
    TOKENS=(__ES_SCHEME__ __ES_HOST__ __ES_INDEX__ __ES_REGION__)
    VALUES=("${ES_SCHEME}" "${ES_HOST}" "${NAME}_visibility" "${VISIBILITY_OPENSEARCH_REGION}")
  fi
}

# Sets REPLY to $1 with every $2 replaced by $3, as literal text. It splits on the token with
# ${x%%"$t"*} and ${x#*"$t"} rather than ${x//t/v}, whose replacement bash 5.2 reads `&` in.
replace_literal() {
  local rest="$1" token="$2" value="$3" out=""
  while [[ "${rest}" == *"${token}"* ]]; do
    out="${out}${rest%%"${token}"*}${value}"
    rest="${rest#*"${token}"}"
  done
  REPLY="${out}${rest}"
}

# Sets REPLY to line $1 with its `#@if:<FLAG>` marker handled and every token filled. Returns 1
# for a line whose flag is not set.
fill_line() {
  local line="$1" flag i
  if [[ "${line}" == *"#@if:"* ]]; then
    flag="${line##*#@if:}"
    [[ "${FLAGS}" == *" ${flag} "* ]] || return 1
    line="${line%%#@if:*}"
    line="${line%"${line##*[![:space:]]}"}"
  fi
  for ((i = 0; i < ${#TOKENS[@]}; i++)); do
    replace_literal "${line}" "${TOKENS[i]}" "${VALUES[i]}"
    line="${REPLY}"
  done
  REPLY="${line}"
}

# Prints fragment file $1 filled with the tokens in use, each line prefixed with indent $2.
# Comment-only lines are left out.
emit_fragment() {
  local file="$1" indent="$2" line
  while IFS= read -r line || [ -n "${line}" ]; do
    case "${line}" in '#'*) continue ;; esac
    fill_line "${line}" || continue
    printf '%s%s\n' "${indent}" "${REPLY}"
  done < "${file}"
}

# Prints base.yaml with each store marker line replaced by its fragment, indented as the marker.
render() {
  local line indent marker
  while IFS= read -r line || [ -n "${line}" ]; do
    indent="${line%%[![:space:]]*}"
    marker="${line#"${indent}"}"
    case "${marker}" in
      __DEFAULT_STORE__)
        use_default_tokens
        emit_fragment "${DEFAULT_FRAGMENT}" "${indent}"
        ;;
      __VISIBILITY_STORE__)
        use_visibility_tokens
        emit_fragment "${VISIBILITY_FRAGMENT}" "${indent}"
        ;;
      *)
        use_base_tokens
        fill_line "${line}" || continue
        printf '%s\n' "${REPLY}"
        ;;
    esac
  done < values/base.yaml
}

# Written beside the output and renamed, so helm never reads a half-written file.
render > "${OUT}.tmp"
mv "${OUT}.tmp" "${OUT}"
echo "Wrote ${OUT}: persistence ${MODE} (${DEFAULT_FRAGMENT}), visibility ${VIS_MODE} (${VISIBILITY_FRAGMENT})."
