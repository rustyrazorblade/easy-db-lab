#!/usr/bin/env bash
#
# Unit tests for bin/state-json.sh, the readers of state.json the bin/ scripts source.
#
# Each reader runs on the state.json files easy-db-lab writes (the 4b golden fixtures, which
# ClusterStateGoldenTest pins to what the Kotlin code saves), so a key that moves in the Kotlin model
# fails here too. No cluster, no network.
#
# Run directly:  bin/state-json.test.sh
# Or via gradle: ./gradlew testStateJsonReaders

set -uo pipefail

BIN_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
GOLDEN="${BIN_DIR}/../src/test/resources/com/rustyrazorblade/easydblab/configuration/golden/4b"
# The pre-4b files, as the release before 4b wrote them; LegacyTargetRead reads them without writing.
LEGACY="${BIN_DIR}/../src/test/resources/com/rustyrazorblade/easydblab/configuration/golden"

# shellcheck source=bin/state-json.sh
source "${BIN_DIR}/state-json.sh"

tests_run=0
tests_failed=0

# Runs reader $1 on fixture $2 and expects it to print $3.
expect() {
  local reader="$1" fixture="$2" want="$3" got
  tests_run=$((tests_run + 1))
  got="$("${reader}" "${fixture_dir:-${GOLDEN}}/${fixture}")"
  if [ "${got}" != "${want}" ]; then
    echo "FAIL: ${reader} ${fixture}: want '${want}', got '${got}'"
    tests_failed=$((tests_failed + 1))
  fi
}

expect state_region spark-state.json eu-central-1
expect state_region rich-state.json us-east-1
expect state_region partial-flush-state.json eu-west-1
expect state_db_private_ips rich-state.json 10.0.1.10,10.0.1.11
expect state_db_private_ips defaults-state.json ""
expect state_emr_cluster_id spark-state.json j-ABC123XYZ
expect state_emr_state spark-state.json WAITING
expect state_emr_cluster_id full-state.json null
expect state_s3_bucket full-state.json example-account-bucket
expect state_data_bucket full-state.json example-data-bucket
expect state_tenant full-state.json acme
expect state_tenant partial-flush-state.json default

# A pre-4b file that no command has saved yet.
fixture_dir="${LEGACY}"
expect state_region spark-state.json eu-central-1
expect state_region partial-flush-state.json eu-west-1
expect state_emr_cluster_id spark-state.json j-ABC123XYZ
expect state_emr_state spark-state.json WAITING
expect state_emr_cluster_id full-state.json null
fixture_dir=""

# Runs reader $1 on pre-4b fixture $2 and on 4b fixture $3, and expects the same output.
expect_same() {
  local reader="$1" legacy="$2" migrated="$3" before after
  tests_run=$((tests_run + 1))
  before="$("${reader}" "${LEGACY}/${legacy}")"
  after="$("${reader}" "${GOLDEN}/${migrated}")"
  if [ "${before}" != "${after}" ]; then
    echo "FAIL: ${reader}: pre-4b ${legacy} gives '${before}', its 4b form ${migrated} gives '${after}'"
    tests_failed=$((tests_failed + 1))
  fi
}

# ClusterStateGoldenTest pins that each pre-4b fixture loads, through LegacyTargetRead, as its 4b
# fixture. A shell fallback that reads a pre-4b file differently from that read fails here.
for pair in full-state.json:full-state.json defaults-state.json:defaults-state.json \
  spark-state.json:spark-state.json rich-state.json:rich-state.json \
  partial-flush-state.json:partial-flush-state.json legacy-input-state.json:legacy-state.json; do
  for reader in state_region state_emr_cluster_id state_emr_state; do
    expect_same "${reader}" "${pair%%:*}" "${pair##*:}"
  done
done

echo "${tests_run} run, ${tests_failed} failed"
[ "${tests_failed}" -eq 0 ]
