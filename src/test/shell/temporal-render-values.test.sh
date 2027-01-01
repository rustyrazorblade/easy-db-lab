#!/usr/bin/env bash
#
# Unit tests for the temporal kit's lib/render-values.sh, which writes values.generated.yaml from
# values/base.yaml and the store fragments, choosing the persistence and visibility stores from
# the kit-ref vars that resolved for --target and --visibility.
#
# No cluster, no network, no yq: each case checks the rendered text with grep and awk. Every
# failure case also checks that no values file is left for helm.
#
# Run directly:  bash src/test/shell/temporal-render-values.test.sh
# Or via gradle: ./gradlew testTemporalRenderValues (CI also runs it under bash 3.2: the bash-3-2 job in pr-checks.yml)

set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
KIT_SRC="${ROOT}/src/main/resources/com/rustyrazorblade/easydblab/kits/temporal"
LIB="${ROOT}/src/main/resources/com/rustyrazorblade/easydblab/configuration/edl-kit-lib.sh"

tests_run=0
tests_failed=0
current_test=""
WORK="$(mktemp -d)"
trap 'rm -rf "${WORK}"' EXIT
mkdir -p "${WORK}/kit"
cp -R "${KIT_SRC}/lib" "${KIT_SRC}/values" "${WORK}/kit/"
OUT="${WORK}/kit/values.generated.yaml"

fail() {
  echo "FAIL: ${current_test}: $1"
  tests_failed=$((tests_failed + 1))
}

start_test() {
  current_test="$1"
  tests_run=$((tests_run + 1))
  rm -f "${OUT}"
}

# Runs the script in the kit dir with the kit runner's environment: every kit-ref var unset and
# every arg at its default, overridden by the VAR=value pairs in "$@".
run_script() {
  (
    cd "${WORK}/kit" &&
      env -i PATH="${PATH}" EDL_KIT_LIB="${LIB}" KIT_NAME=temporal-postgres \
        TARGET= VISIBILITY= PERSISTENCE=auto HISTORY_SHARDS=512 \
        "$@" "${BASH}" lib/render-values.sh
  ) > "${WORK}/out.txt" 2>&1
}

# A postgres kit target, as the CLI resolves it.
PG_TARGET=(TARGET=postgres TARGET_PG_HOST=10.0.1.5 TARGET_PG_PORT=30432 TARGET_PG_USER=postgres TARGET_PG_DATABASE=postgres)
# A postgres kit as --visibility.
PG_VISIBILITY=(VISIBILITY=postgres VISIBILITY_PG_HOST=10.0.1.7 VISIBILITY_PG_PORT=30432 VISIBILITY_PG_USER=postgres VISIBILITY_PG_DATABASE=postgres)
# The built-in Cassandra on three db nodes.
BUILTIN_CQL=(TARGET=cassandra KIT_NAME=temporal-cassandra TARGET_CQL_HOSTS=10.0.1.5,10.0.1.6,10.0.1.7 TARGET_CQL_PORT=9042 TARGET_CQL_DATACENTER=us-west-2)

# Prints the rendered default (persistence) store block.
default_store() {
  awk '/^        default:$/ {on = 1; next} /^        visibility:$/ {on = 0} on' "${OUT}"
}

# Prints the rendered visibility store block.
visibility_store() {
  awk '/^        visibility:$/ {on = 1; next} on && /^    [^ ]/ {on = 0} on' "${OUT}"
}

# Checks that the script, whose exit status is $1, succeeded and wrote the values file.
expect_rendered() {
  if [ "$1" -ne 0 ] || [ ! -f "${OUT}" ]; then
    fail "exit $1, no values file: $(cat "${WORK}/out.txt")"
    return 1
  fi
}

# Checks that the script failed, printed $1 and left no values file.
expect_failure_naming() {
  if [ -f "${OUT}" ]; then
    fail "a values file was written"
  elif ! grep -qF -- "$1" "${WORK}/out.txt"; then
    fail "output does not name '$1': $(cat "${WORK}/out.txt")"
  fi
}

# Checks that block text $1 holds the line $2 (leading spaces ignored).
expect_line() {
  printf '%s\n' "$1" | sed 's/^ *//' | grep -qxF -- "$2" || fail "missing line '$2' in:
$1"
}

expect_no_line() {
  if printf '%s\n' "$1" | grep -qF -- "$2"; then fail "unexpected '$2' in:
$1"; fi
}


test_kit_cql_target_schema_job_skips_host_lookup() {
  start_test "kit cql target sets the schema tool's host-lookup env"
  run_script TARGET=ferrosa TARGET_CQL_HOSTS=10.0.1.5 TARGET_CQL_PORT=30942 "${PG_VISIBILITY[@]}"; expect_rendered $? || return
  local admintools
  admintools="$(awk '/^admintools:$/ {on = 1; next} on && /^[^ ]/ {on = 0} on' "${OUT}")"
  expect_line "${admintools}" "- name: CASSANDRA_DISABLE_INITIAL_HOST_LOOKUP"
  expect_line "${admintools}" 'value: "true"'
  start_test "built-in cassandra leaves the schema tool's host lookup on"
  run_script "${BUILTIN_CQL[@]}" "${PG_VISIBILITY[@]}"; expect_rendered $? || return
  expect_no_line "$(cat "${OUT}")" "CASSANDRA_DISABLE_INITIAL_HOST_LOOKUP"
  expect_no_line "$(cat "${OUT}")" "additionalEnv:"
}

test_cql_keyspace_name_limit() {
  local name48 name49
  name48="t$(printf 'a%.0s' $(seq 1 47))"
  name49="${name48}b"
  start_test "a 48-character keyspace name renders"
  run_script "${BUILTIN_CQL[@]}" KIT_NAME="${name48}" "${PG_VISIBILITY[@]}"; expect_rendered $? || return
  expect_line "$(default_store)" "keyspace: \"${name48}\""
  start_test "a 49-character keyspace name fails"
  run_script "${BUILTIN_CQL[@]}" KIT_NAME="${name49}" "${PG_VISIBILITY[@]}" && { fail "script succeeded"; return; }
  expect_failure_naming "would exceed 48 characters, the Cassandra limit"
  start_test "a 49-character name is fine for a SQL store"
  run_script "${PG_TARGET[@]}" KIT_NAME="${name49}"; expect_rendered $? || return
}

test_pg_target_defaults_visibility_to_target() {
  start_test "pg target defaults visibility to the target"
  run_script "${PG_TARGET[@]}"; expect_rendered $? || return
  local d v
  d="$(default_store)"
  v="$(visibility_store)"
  expect_line "${d}" "sql:"
  expect_line "${d}" 'connectAddr: "10.0.1.5:30432"'
  expect_line "${d}" 'databaseName: "temporal_postgres"'
  expect_line "${v}" "sql:"
  expect_line "${v}" 'connectAddr: "10.0.1.5:30432"'
  expect_line "${v}" 'databaseName: "temporal_postgres_visibility"'
}

test_cql_target_with_pg_visibility() {
  start_test "cql target with pg visibility"
  run_script "${BUILTIN_CQL[@]}" "${PG_VISIBILITY[@]}"; expect_rendered $? || return
  local d v
  d="$(default_store)"
  v="$(visibility_store)"
  expect_line "${d}" "cassandra:"
  expect_line "${d}" 'hosts: "10.0.1.5,10.0.1.6,10.0.1.7"'
  expect_line "${d}" "port: 9042"
  expect_line "${d}" 'datacenter: "us-west-2"'
  expect_line "${d}" 'keyspace: "temporal_cassandra"'
  expect_line "${v}" "sql:"
  expect_line "${v}" 'connectAddr: "10.0.1.7:30432"'
  expect_line "${v}" 'databaseName: "temporal_cassandra_visibility"'
}

test_rf_is_min_of_three_and_hosts() {
  start_test "replication factor is min(3, hosts)"
  run_script "${BUILTIN_CQL[@]}" TARGET_CQL_HOSTS=10.0.1.5 "${PG_VISIBILITY[@]}"; expect_rendered $? || return
  expect_line "$(default_store)" "replicationFactor: 1"
  start_test "replication factor is capped at 3"
  run_script "${BUILTIN_CQL[@]}" TARGET_CQL_HOSTS=10.0.1.1,10.0.1.2,10.0.1.3,10.0.1.4,10.0.1.5 "${PG_VISIBILITY[@]}"; expect_rendered $? || return
  expect_line "$(default_store)" "replicationFactor: 3"
}

test_kit_cql_target_lists_first_three_of_100_hosts() {
  start_test "kit cql target lists the first three of 100 hosts"
  local hosts="" i d
  for ((i = 100; i < 200; i++)); do hosts="${hosts:+${hosts},}10.0.1.${i}"; done
  run_script TARGET=ferrosa KIT_NAME=temporal-ferrosa TARGET_CQL_HOSTS="${hosts}" TARGET_CQL_PORT=30942 \
    "${PG_VISIBILITY[@]}"; expect_rendered $? || return
  d="$(default_store)"
  expect_line "${d}" 'hosts: "10.0.1.100,10.0.1.101,10.0.1.102"'
  expect_line "${d}" "replicationFactor: 3"
  expect_line "${d}" "disableInitialHostLookup: true"
}

test_builtin_cassandra_lists_every_host() {
  start_test "built-in cassandra lists every host"
  run_script "${BUILTIN_CQL[@]}" TARGET_CQL_HOSTS=10.0.1.1,10.0.1.2,10.0.1.3,10.0.1.4,10.0.1.5 "${PG_VISIBILITY[@]}"; expect_rendered $? || return
  local d
  d="$(default_store)"
  expect_line "${d}" 'hosts: "10.0.1.1,10.0.1.2,10.0.1.3,10.0.1.4,10.0.1.5"'
  expect_no_line "${d}" "disableInitialHostLookup"
}

test_cql_datacenter_omitted_when_unset() {
  start_test "cql datacenter omitted when unset"
  run_script "${BUILTIN_CQL[@]}" TARGET_CQL_DATACENTER= "${PG_VISIBILITY[@]}"; expect_rendered $? || return
  expect_no_line "$(default_store)" "datacenter"
}

test_kit_cql_target_disables_host_lookup() {
  start_test "kit cql target disables host lookup"
  run_script TARGET=ferrosa TARGET_CQL_HOSTS=10.0.1.5 TARGET_CQL_PORT=30942 "${PG_VISIBILITY[@]}"; expect_rendered $? || return
  expect_line "$(default_store)" "disableInitialHostLookup: true"
}

test_builtin_cassandra_keeps_host_lookup() {
  start_test "built-in cassandra keeps host lookup"
  run_script "${BUILTIN_CQL[@]}" "${PG_VISIBILITY[@]}"; expect_rendered $? || return
  expect_no_line "$(default_store)" "disableInitialHostLookup"
}

test_cql_target_with_opensearch_visibility_signed() {
  start_test "cql target with signed opensearch visibility"
  run_script "${BUILTIN_CQL[@]}" VISIBILITY=opensearch VISIBILITY_OPENSEARCH_URL=https://vpc-x.example:443 \
    VISIBILITY_OPENSEARCH_SIGNING=aws-sigv4 VISIBILITY_OPENSEARCH_REGION=us-west-2; expect_rendered $? || return
  local v
  v="$(visibility_store)"
  expect_line "${v}" "elasticsearch:"
  expect_line "${v}" "version: v7"
  expect_line "${v}" 'visibility: "temporal_cassandra_visibility"'
  expect_line "${v}" "aws-request-signing:"
  expect_line "${v}" "enabled: true"
  expect_line "${v}" 'region: "us-west-2"'
  expect_line "${v}" "credentialProvider: aws-sdk-default"
  expect_no_line "${v}" "#@if"
}

test_opensearch_unsigned_omits_signing_block() {
  start_test "unsigned opensearch omits the signing block"
  run_script "${BUILTIN_CQL[@]}" VISIBILITY=opensearch-kit VISIBILITY_OPENSEARCH_URL=http://10.0.1.5:30920 \
    VISIBILITY_OPENSEARCH_SIGNING= VISIBILITY_OPENSEARCH_REGION=; expect_rendered $? || return
  local v
  v="$(visibility_store)"
  expect_no_line "${v}" "aws-request-signing"
  expect_no_line "${v}" "credentialProvider"
}

test_opensearch_url_parsed() {
  start_test "opensearch https url parsed"
  run_script "${BUILTIN_CQL[@]}" VISIBILITY=opensearch VISIBILITY_OPENSEARCH_URL=https://vpc-x.example:443 \
    VISIBILITY_OPENSEARCH_SIGNING=aws-sigv4 VISIBILITY_OPENSEARCH_REGION=us-west-2; expect_rendered $? || return
  local v
  v="$(visibility_store)"
  expect_line "${v}" 'scheme: "https"'
  expect_line "${v}" 'host: "vpc-x.example:443"'
  start_test "opensearch http url parsed"
  run_script "${BUILTIN_CQL[@]}" VISIBILITY=os VISIBILITY_OPENSEARCH_URL=http://10.0.1.5:30920; expect_rendered $? || return
  v="$(visibility_store)"
  expect_line "${v}" 'scheme: "http"'
  expect_line "${v}" 'host: "10.0.1.5:30920"'
  start_test "opensearch url without a port uses the scheme's port"
  run_script "${BUILTIN_CQL[@]}" VISIBILITY=os VISIBILITY_OPENSEARCH_URL=https://vpc-y.example/; expect_rendered $? || return
  expect_line "$(visibility_store)" 'host: "vpc-y.example:443"'
}

test_opensearch_wins_over_pg_visibility() {
  start_test "opensearch wins over pg visibility"
  run_script "${BUILTIN_CQL[@]}" "${PG_VISIBILITY[@]}" VISIBILITY_OPENSEARCH_URL=http://10.0.1.8:30920; expect_rendered $? || return
  local v
  v="$(visibility_store)"
  expect_line "${v}" "elasticsearch:"
  expect_no_line "${v}" "sql:"
}

test_pg_target_with_opensearch_visibility() {
  start_test "pg target with opensearch visibility"
  run_script "${PG_TARGET[@]}" VISIBILITY=os VISIBILITY_OPENSEARCH_URL=http://10.0.1.8:30920; expect_rendered $? || return
  expect_line "$(default_store)" "sql:"
  expect_line "$(visibility_store)" "elasticsearch:"
}

test_cql_target_without_visibility_fails() {
  start_test "cql target without visibility fails"
  run_script "${BUILTIN_CQL[@]}" && { fail "script succeeded"; return; }
  expect_failure_naming "--visibility is required when --target is a CQL store"
}

test_auto_prefers_cql_on_dual_target() {
  start_test "auto prefers cql on a dual target"
  run_script TARGET=ferrosa TARGET_CQL_HOSTS=10.0.1.5 TARGET_CQL_PORT=30942 TARGET_PG_HOST=10.0.1.5 \
    TARGET_PG_PORT=30532 TARGET_PG_USER= "${PG_VISIBILITY[@]}"; expect_rendered $? || return
  expect_line "$(default_store)" "cassandra:"
}

test_persistence_sql_override_on_dual_target() {
  start_test "--persistence sql on a dual target"
  run_script TARGET=dual TARGET_CQL_HOSTS=10.0.1.5 TARGET_CQL_PORT=30942 TARGET_PG_HOST=10.0.1.5 \
    TARGET_PG_PORT=30532 TARGET_PG_USER=postgres PERSISTENCE=sql; expect_rendered $? || return
  expect_line "$(default_store)" "sql:"
  expect_line "$(default_store)" 'connectAddr: "10.0.1.5:30532"'
}

test_persistence_cql_on_pg_only_target_fails() {
  start_test "--persistence cql on a pg-only target fails"
  run_script "${PG_TARGET[@]}" PERSISTENCE=cql && { fail "script succeeded"; return; }
  expect_failure_naming "--persistence cql needs a target with a cql endpoint"
}

test_persistence_sql_on_cql_only_target_fails() {
  start_test "--persistence sql on a cql-only target fails"
  run_script "${BUILTIN_CQL[@]}" "${PG_VISIBILITY[@]}" PERSISTENCE=sql && { fail "script succeeded"; return; }
  expect_failure_naming "--persistence sql needs a target with a postgresql endpoint"
}

test_persistence_invalid_value_fails() {
  start_test "invalid --persistence fails"
  run_script "${PG_TARGET[@]}" PERSISTENCE=mysql && { fail "script succeeded"; return; }
  expect_failure_naming "--persistence 'mysql' is not valid; use auto, cql or sql"
}

test_empty_pg_user_fails_naming_sql_capability() {
  start_test "empty pg user fails naming the sql capability"
  run_script "${BUILTIN_CQL[@]}" VISIBILITY=ferrosa VISIBILITY_PG_HOST=10.0.1.5 VISIBILITY_PG_PORT=30532 \
    VISIBILITY_PG_USER= && { fail "script succeeded"; return; }
  expect_failure_naming "kit 'ferrosa' declares no sql capability"
}

test_no_target_vars_fails() {
  start_test "a target with no vars fails"
  run_script TARGET=redis && { fail "script succeeded"; return; }
  expect_failure_naming "--target redis serves neither cql nor postgresql"
}

test_visibility_with_no_vars_fails() {
  start_test "a visibility kit with no vars fails"
  run_script "${PG_TARGET[@]}" VISIBILITY=redis && { fail "script succeeded"; return; }
  expect_failure_naming "--visibility redis serves neither opensearch nor postgresql"
}

test_history_shards_rendered() {
  start_test "--history-shards rendered"
  run_script "${PG_TARGET[@]}" HISTORY_SHARDS=1024; expect_rendered $? || return
  grep -qx '      numHistoryShards: 1024' "${OUT}" || fail "numHistoryShards is not 1024: $(grep numHistoryShards "${OUT}")"
}

test_name_underscored() {
  start_test "store names underscored"
  run_script "${PG_TARGET[@]}" KIT_NAME=temporal-pg; expect_rendered $? || return
  expect_line "$(visibility_store)" 'databaseName: "temporal_pg_visibility"'
  expect_line "$(default_store)" 'databaseName: "temporal_pg"'
}

test_value_with_slash_ampersand_pipe_is_literal() {
  start_test "a value with / & | is literal"
  run_script TARGET=postgres TARGET_PG_HOST='a/b&c|d' TARGET_PG_PORT=30432 TARGET_PG_USER=postgres; expect_rendered $? || return
  expect_line "$(default_store)" 'connectAddr: "a/b&c|d:30432"'
}

test_rendered_file_has_no_markers_or_tokens() {
  start_test "no marker or token is left"
  run_script "${BUILTIN_CQL[@]}" VISIBILITY=opensearch VISIBILITY_OPENSEARCH_URL=https://vpc-x.example:443 \
    VISIBILITY_OPENSEARCH_SIGNING=aws-sigv4 VISIBILITY_OPENSEARCH_REGION=us-west-2; expect_rendered $? || return
  if grep -nE '__[A-Z_]+__|#@if' "${OUT}"; then fail "a placeholder is left"; fi
}

test_base_values_rendered() {
  start_test "node selectors, schema limits and metrics rendered"
  run_script "${PG_TARGET[@]}"; expect_rendered $? || return
  local f
  f="$(cat "${OUT}")"
  [ "$(grep -c '^    type: app$' "${OUT}")" -eq 3 ] || fail "expected three type: app node selectors"
  expect_line "${f}" "backoffLimit: 100"
  expect_line "${f}" "activeDeadlineSeconds: 840"
  expect_line "${f}" 'listenAddress: "0.0.0.0:9090"'
}

test_failure_removes_an_earlier_values_file() {
  start_test "a failed start removes an earlier values file"
  echo "stale: true" > "${OUT}"
  run_script "${PG_TARGET[@]}" PERSISTENCE=bogus && { fail "script succeeded"; return; }
  expect_failure_naming "--persistence 'bogus' is not valid"
}


test_history_shards_invalid_fails() {
  local value
  for value in abc 5x '' 0 05 0512; do
    start_test "--history-shards '${value}' fails"
    run_script "${PG_TARGET[@]}" HISTORY_SHARDS="${value}" && { fail "script succeeded"; continue; }
    expect_failure_naming "--history-shards '${value}' is not valid; use a positive whole number with no leading zero."
  done
}

test_opensearch_url_without_scheme_fails() {
  start_test "an opensearch url with no scheme fails"
  run_script "${BUILTIN_CQL[@]}" VISIBILITY=os VISIBILITY_OPENSEARCH_URL=vpc-x.example:443 && { fail "script succeeded"; return; }
  expect_failure_naming "OpenSearch URL 'vpc-x.example:443' has no scheme"
}

test_opensearch_url_bad_scheme_fails() {
  start_test "an opensearch url with an ftp scheme fails"
  run_script "${BUILTIN_CQL[@]}" VISIBILITY=os VISIBILITY_OPENSEARCH_URL=ftp://vpc-x.example && { fail "script succeeded"; return; }
  expect_failure_naming "OpenSearch URL scheme 'ftp' is not http or https"
}

test_opensearch_http_url_defaults_to_port_80() {
  start_test "an http opensearch url with no port uses 80"
  run_script "${BUILTIN_CQL[@]}" VISIBILITY=os VISIBILITY_OPENSEARCH_URL=http://search.example/; expect_rendered $? || return
  local v
  v="$(visibility_store)"
  expect_line "${v}" 'scheme: "http"'
  expect_line "${v}" 'host: "search.example:80"'
}

test_opensearch_unknown_signing_fails() {
  start_test "an unknown opensearch signing value fails"
  run_script "${BUILTIN_CQL[@]}" VISIBILITY=opensearch VISIBILITY_OPENSEARCH_URL=https://vpc-x.example \
    VISIBILITY_OPENSEARCH_SIGNING=basic && { fail "script succeeded"; return; }
  expect_failure_naming "request signing 'basic' is not supported"
}

test_empty_target_pg_user_fails() {
  start_test "an sql target with no pg user fails"
  run_script TARGET=ferrosa TARGET_CQL_HOSTS=10.0.1.5 TARGET_CQL_PORT=30942 TARGET_PG_HOST=10.0.1.5 \
    TARGET_PG_PORT=30532 TARGET_PG_USER= PERSISTENCE=sql "${PG_VISIBILITY[@]}" && { fail "script succeeded"; return; }
  expect_failure_naming "--target ferrosa has no PostgreSQL user: kit 'ferrosa' declares no sql capability"
  start_test "a pg-only target with no pg user and no --visibility fails"
  run_script TARGET=pgonly TARGET_PG_HOST=10.0.1.5 TARGET_PG_PORT=30532 TARGET_PG_USER= && { fail "script succeeded"; return; }
  expect_failure_naming "--target pgonly has no PostgreSQL user: kit 'pgonly' declares no sql capability"
}

test_kit_cql_target_trims_at_two_and_three_hosts() {
  local d
  start_test "kit cql target keeps both of 2 hosts"
  run_script TARGET=ferrosa TARGET_CQL_HOSTS=10.0.1.5,10.0.1.6 TARGET_CQL_PORT=30942 "${PG_VISIBILITY[@]}"; expect_rendered $? || return
  d="$(default_store)"
  expect_line "${d}" 'hosts: "10.0.1.5,10.0.1.6"'
  expect_line "${d}" "replicationFactor: 2"
  start_test "kit cql target keeps all of 3 hosts"
  run_script TARGET=ferrosa TARGET_CQL_HOSTS=10.0.1.5,10.0.1.6,10.0.1.7 TARGET_CQL_PORT=30942 "${PG_VISIBILITY[@]}"; expect_rendered $? || return
  d="$(default_store)"
  expect_line "${d}" 'hosts: "10.0.1.5,10.0.1.6,10.0.1.7"'
  expect_line "${d}" "replicationFactor: 3"
}

test_pg_target_defaults_visibility_to_target
test_cql_target_with_pg_visibility
test_rf_is_min_of_three_and_hosts
test_kit_cql_target_lists_first_three_of_100_hosts
test_builtin_cassandra_lists_every_host
test_cql_datacenter_omitted_when_unset
test_kit_cql_target_disables_host_lookup
test_builtin_cassandra_keeps_host_lookup
test_cql_target_with_opensearch_visibility_signed
test_opensearch_unsigned_omits_signing_block
test_opensearch_url_parsed
test_opensearch_wins_over_pg_visibility
test_pg_target_with_opensearch_visibility
test_cql_target_without_visibility_fails
test_auto_prefers_cql_on_dual_target
test_persistence_sql_override_on_dual_target
test_persistence_cql_on_pg_only_target_fails
test_persistence_sql_on_cql_only_target_fails
test_persistence_invalid_value_fails
test_empty_pg_user_fails_naming_sql_capability
test_no_target_vars_fails
test_visibility_with_no_vars_fails
test_history_shards_rendered
test_name_underscored
test_value_with_slash_ampersand_pipe_is_literal
test_rendered_file_has_no_markers_or_tokens
test_base_values_rendered
test_failure_removes_an_earlier_values_file
test_history_shards_invalid_fails
test_opensearch_url_without_scheme_fails
test_opensearch_url_bad_scheme_fails
test_opensearch_http_url_defaults_to_port_80
test_opensearch_unknown_signing_fails
test_empty_target_pg_user_fails
test_kit_cql_target_trims_at_two_and_three_hosts
test_kit_cql_target_schema_job_skips_host_lookup
test_cql_keyspace_name_limit

echo "temporal render-values (${BASH_VERSION}): ${tests_run} tests, ${tests_failed} failed"
[ "${tests_failed}" -eq 0 ]
