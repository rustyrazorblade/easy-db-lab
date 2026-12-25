#!/usr/bin/env bash
#
# Unit tests for the shared kit shell library, configuration/edl-kit-lib.sh.
#
# Every case runs the library in a fresh shell under `set -euo pipefail`, with the bash that runs
# this file ($BASH), so a run under /bin/bash checks bash 3.2. kubectl, curl, date and sleep are
# stubbed (kit-stubs.sh): kubectl reports the pod phases a case scripts, so no wait loop hangs.
#
# Run directly:  bash src/test/shell/kit-lib.test.sh
# Or via gradle: ./gradlew testKitShellLib

set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
LIB="${ROOT}/src/main/resources/com/rustyrazorblade/easydblab/configuration/edl-kit-lib.sh"
# shellcheck source=kit-stubs.sh
. "${ROOT}/src/test/shell/kit-stubs.sh"

tests_run=0
tests_failed=0
WORK="$(mktemp -d)"
trap 'rm -rf "${WORK}"' EXIT
export STUB_STATE="${WORK}/state"
write_kit_stubs "${WORK}/stubs"

fail() {
  echo "FAIL: ${current_test}: $1"
  tests_failed=$((tests_failed + 1))
}

start_test() {
  current_test="$1"
  tests_run=$((tests_run + 1))
  reset_kit_stub_state
}

# Runs shell code $1 after sourcing the library, under set -euo pipefail. Sets rc, and out and err
# to what it printed.
run_lib() {
  (
    cd "${WORK}" &&
      PATH="${WORK}/stubs:${PATH}" KIT_NAME=bench-ch KUBECONFIG="${WORK}/kubeconfig" CONTROL_HOST_PRIVATE=10.0.0.5 \
        EDL_KIT_LIB="${LIB}" EDL_POLL_SECONDS=0 "${BASH}" -c "set -euo pipefail; . \"\${EDL_KIT_LIB}\"; $1"
  ) > "${WORK}/out" 2> "${WORK}/err"
  rc=$?
  out="$(cat "${WORK}/out")"
  err="$(cat "${WORK}/err")"
}

calls() { cat "${STUB_STATE}/kubectl.calls" 2>/dev/null; }

test_no_app_node_fails_with_the_message() {
  start_test "no app node"
  run_lib 'edl_require_app_node clickhouse-benchmark'
  [ "${rc}" -ne 0 ] || fail "exited 0"
  [ "${err}" = "clickhouse-benchmark needs an app node (type=app); this cluster has none" ] || fail "message: ${err}"
  grep -Fqx 'get nodes -l type=app -o name' <<< "$(calls)" || fail "did not read the app nodes: $(calls)"
}

test_an_app_node_passes() {
  start_test "app node"
  echo "node/app0" > "${STUB_STATE}/app-nodes"
  run_lib 'edl_require_app_node sysbench'
  [ "${rc}" -eq 0 ] || fail "exited ${rc}: ${err}"
}

test_overrides_without_a_configmap_pin_to_app_nodes() {
  start_test "overrides without a ConfigMap"
  run_lib 'edl_pod_overrides'
  [ "${rc}" -eq 0 ] || { fail "exited ${rc}: ${err}"; return; }
  [ "$(jq -r '.spec.nodeSelector.type' <<< "${out}")" = app ] || fail "no app nodeSelector: ${out}"
  [ "$(jq -r '.spec.volumes // "none"' <<< "${out}")" = none ] || fail "a volume with no ConfigMap: ${out}"
}

test_overrides_with_a_configmap_mount_it_in_the_container() {
  start_test "overrides with a ConfigMap"
  run_lib 'edl_pod_overrides edl-q-1 /edl run'
  [ "${rc}" -eq 0 ] || { fail "exited ${rc}: ${err}"; return; }
  [ "$(jq -r '.spec.nodeSelector.type' <<< "${out}")" = app ] || fail "no app nodeSelector: ${out}"
  [ "$(jq -r '.spec.volumes | length' <<< "${out}")" = 1 ] || fail "not one volume: ${out}"
  local volume
  volume="$(jq -r '.spec.volumes[0].name' <<< "${out}")"
  [ "$(jq -r '.spec.volumes[0].configMap.name' <<< "${out}")" = edl-q-1 ] || fail "wrong ConfigMap: ${out}"
  [ "$(jq -r '.spec.containers[0].name' <<< "${out}")" = run ] || fail "wrong container: ${out}"
  [ "$(jq -r '.spec.containers[0].volumeMounts[0].mountPath' <<< "${out}")" = /edl ] || fail "wrong mount path: ${out}"
  [ "$(jq -r '.spec.containers[0].volumeMounts[0].name' <<< "${out}")" = "${volume}" ] || fail "mount does not name the volume: ${out}"
}

test_overrides_reject_names_that_are_not_dns_names() {
  start_test "overrides reject bad names"
  run_lib "edl_pod_overrides 'Bad_Name' /edl run"
  [ "${rc}" -ne 0 ] || fail "accepted a bad ConfigMap name"
  grep -q "Bad_Name" <<< "${err}" || fail "did not name the value: ${err}"
  run_lib "edl_pod_overrides edl-q-1 /edl 'Run\"'"
  [ "${rc}" -ne 0 ] || fail "accepted a bad container name"
  run_lib "edl_pod_overrides edl-q-1 'edl' run"
  [ "${rc}" -ne 0 ] || fail "accepted a relative mount path"
}

test_resource_names_end_in_a_timestamp_and_labels_name_kit_and_role() {
  start_test "names and labels"
  run_lib 'KIT_NAME=clickhouse-benchmark-clickhouse edl_resource_name run'
  [ "${out}" = clickhouse-benchmark-clickhouse-run-1700000000 ] || fail "name: ${out}"
  run_lib 'KIT_NAME=sysbench-tidb edl_labels sysbench-run'
  [ "${out}" = "easydblab/kit=sysbench-tidb,easydblab/role=sysbench-run" ] || fail "labels: ${out}"
}

test_configmap_missing_file_calls_no_create() {
  start_test "ConfigMap missing file"
  run_lib "edl_create_configmap cm1 benchmark-run queries.sql=${WORK}/nope.sql"
  [ "${rc}" -ne 0 ] || fail "exited 0"
  grep -Fq "${WORK}/nope.sql" <<< "${err}" || fail "did not name the path: ${err}"
  if grep -q '^create' <<< "$(calls)"; then fail "called kubectl create: $(calls)"; fi
}

test_configmap_empty_file_fails() {
  start_test "ConfigMap empty file"
  : > "${WORK}/empty.sql"
  run_lib "edl_create_configmap cm1 benchmark-run queries.sql=${WORK}/empty.sql"
  [ "${rc}" -ne 0 ] || fail "exited 0"
  grep -Fq "${WORK}/empty.sql" <<< "${err}" || fail "did not name the path: ${err}"
}

test_configmap_over_the_size_limit_fails_before_the_cluster() {
  start_test "ConfigMap size limit"
  head -c 600000 /dev/zero | tr '\0' 'a' > "${WORK}/a.sql"
  head -c 400001 /dev/zero | tr '\0' 'b' > "${WORK}/b.sh"
  run_lib "edl_create_configmap cm1 benchmark-run queries.sql=${WORK}/a.sql run.sh=${WORK}/b.sh"
  [ "${rc}" -ne 0 ] || fail "exited 0"
  grep -q "1000001" <<< "${err}" || fail "did not give the size: ${err}"
  grep -q "1000000" <<< "${err}" || fail "did not give the limit: ${err}"
  [ -z "$(calls)" ] || fail "called kubectl: $(calls)"
}

# A kit passes --flag to name the flag whose file the user chose; the error then names it.
test_configmap_over_the_size_limit_names_the_flag() {
  start_test "ConfigMap size limit names the flag"
  head -c 1000001 /dev/zero | tr '\0' 'a' > "${WORK}/a.sql"
  run_lib "edl_create_configmap --flag --queries-file cm1 benchmark-run queries.sql=${WORK}/a.sql"
  [ "${rc}" -ne 0 ] || fail "exited 0"
  grep -Fq "the file given by --queries-file is too large" <<< "${err}" || fail "did not name the flag: ${err}"
  grep -q "1000001" <<< "${err}" || fail "did not give the size: ${err}"
  [ -z "$(calls)" ] || fail "called kubectl: $(calls)"

  start_test "ConfigMap --flag within the limit"
  echo "SELECT 1" > "${WORK}/q.sql"
  run_lib "edl_create_configmap --flag --queries-file cm1 benchmark-run queries.sql=${WORK}/q.sql"
  [ "${rc}" -eq 0 ] || { fail "exited ${rc}: ${err}"; return; }
  grep -Fqx "create configmap cm1 --from-file=queries.sql=${WORK}/q.sql --dry-run=client -o yaml" <<< "$(calls)" ||
    fail "--flag was taken as the name or a file: $(calls)"

  start_test "ConfigMap --flag with no name"
  run_lib "edl_create_configmap --flag"
  [ "${rc}" -ne 0 ] || fail "exited 0"
  grep -Fq "needs a flag name" <<< "${err}" || fail "message: ${err}"
}

test_configmap_is_created_with_its_labels_in_one_call() {
  start_test "ConfigMap labelled create"
  echo "SELECT 1" > "${WORK}/q.sql"
  echo "echo run" > "${WORK}/run.sh"
  run_lib "edl_create_configmap cm1 benchmark-run queries.sql=${WORK}/q.sql run-benchmark.sh=${WORK}/run.sh"
  [ "${rc}" -eq 0 ] || { fail "exited ${rc}: ${err}"; return; }
  local all
  all="$(calls)"
  grep -Fqx "create configmap cm1 --from-file=queries.sql=${WORK}/q.sql --from-file=run-benchmark.sh=${WORK}/run.sh --dry-run=client -o yaml" <<< "${all}" ||
    fail "no client-side configmap render: ${all}"
  grep -Fqx "label --local -f - easydblab/kit=bench-ch easydblab/role=benchmark-run -o yaml" <<< "${all}" || fail "no local label: ${all}"
  grep -Fqx "create -f -" <<< "${all}" || fail "did not end with create: ${all}"
  if grep -q '^apply' <<< "${all}"; then fail "used apply: ${all}"; fi
  grep -Fq "# label easydblab/role=benchmark-run" "${STUB_STATE}/configmap.1" || fail "the created ConfigMap has no labels: $(cat "${STUB_STATE}/configmap.1")"
}

test_active_pods_lists_only_pods_that_have_not_ended() {
  start_test "active pods"
  printf '%s\n' "bench-ch-benchmark-run-1 Pending" "bench-ch-benchmark-run-0 Succeeded" > "${STUB_STATE}/pods"
  run_lib 'edl_active_pods benchmark-run'
  [ "${rc}" -eq 0 ] || fail "exited ${rc}: ${err}"
  [ "${out}" = bench-ch-benchmark-run-1 ] || fail "listed: ${out}"
  grep -Fq -- "-l easydblab/kit=bench-ch,easydblab/role=benchmark-run" <<< "$(calls)" || fail "wrong selector: $(calls)"
}

test_a_pod_that_ended_before_it_was_seen_running_returns_at_once() {
  start_test "Succeeded on the first poll"
  echo "Succeeded|||0" > "${STUB_STATE}/state.default"
  EDL_POD_START_TIMEOUT_SECONDS=600 run_lib 'edl_wait_for_pod_running p1'
  [ "${rc}" -eq 0 ] || fail "exited ${rc}: ${err}"
  [ "$(grep -c '^get pod' <<< "$(calls)")" -eq 1 ] || fail "polled more than once: $(calls)"
}

test_each_pull_error_fails_fast_with_reason_message_and_events() {
  local reason
  for reason in ErrImagePull ImagePullBackOff InvalidImageName; do
    start_test "pull error ${reason}"
    echo "Pending|${reason}|Back-off pulling image clickhouse/clickhouse-server:25.44|" > "${STUB_STATE}/state.default"
    run_lib 'edl_wait_for_pod_running p1'
    [ "${rc}" -ne 0 ] || fail "exited 0"
    grep -q "${reason}" <<< "${err}" || fail "did not print the reason: ${err}"
    grep -q "Back-off pulling image clickhouse/clickhouse-server:25.44" <<< "${err}" || fail "did not print the message: ${err}"
    grep -q "Events: stub describe events for p1" <<< "${err}" || fail "did not print the events: ${err}"
    [ "$(grep -c '^get pod' <<< "$(calls)")" -eq 1 ] || fail "did not fail on the first poll: $(calls)"
    # A pod left Pending would keep its role label and block the next start or prepare.
    grep -Fqx "delete pod p1 --ignore-not-found" <<< "$(calls)" || fail "did not delete the pod: $(calls)"
  done
}

test_a_pod_pending_past_the_limit_fails_and_is_described() {
  start_test "start timeout"
  echo "Pending|ContainerCreating||" > "${STUB_STATE}/state.default"
  export EDL_POD_START_TIMEOUT_SECONDS=3
  run_lib 'edl_wait_for_pod_running p1'
  unset EDL_POD_START_TIMEOUT_SECONDS
  [ "${rc}" -ne 0 ] || fail "exited 0"
  grep -q "pod p1 did not start within 3 seconds" <<< "${err}" || fail "no limit message: ${err}"
  grep -q "Events: stub describe events for p1" <<< "${err}" || fail "did not describe the pod: ${err}"
  grep -Fqx "delete pod p1 --ignore-not-found" <<< "$(calls)" || fail "did not delete the pod: $(calls)"
}

test_a_failed_get_is_a_retry_not_a_phase() {
  start_test "failed get retried"
  printf '%s\n' ERROR ERROR "Running|||" > "${STUB_STATE}/state.default"
  run_lib 'edl_wait_for_pod_running p1'
  [ "${rc}" -eq 0 ] || fail "exited ${rc}: ${err}"
  [ "$(grep -c '^get pod' <<< "$(calls)")" -eq 3 ] || fail "did not retry: $(calls)"
}

test_a_deleted_pod_fails_every_wait() {
  local fn
  for fn in edl_wait_for_pod_running edl_wait_for_pod_exit "edl_follow_pod_logs p1 echo; :"; do
    start_test "NotFound in ${fn%% *}"
    echo NOTFOUND > "${STUB_STATE}/state.default"
    case "${fn}" in
      edl_follow*) run_lib "${fn}" ;;
      *) run_lib "${fn} p1" ;;
    esac
    [ "${rc}" -ne 0 ] || fail "exited 0"
    grep -Fqx "pod p1 was deleted" <<< "${err}" || fail "message: ${err}"
  done
}

handler_code='seen() { printf "%s\n" "$1" >> "${STUB_STATE}/handled"; }'

test_a_cut_stream_resumes_from_the_last_timestamp_while_the_pod_runs() {
  start_test "resume after a cut stream"
  printf '%s\n' "2026-10-15T10:00:01.000000001Z first" "2026-10-15T10:00:11.000000002Z second" > "${STUB_STATE}/log.1"
  printf '%s\n' "2026-10-15T10:00:21.000000003Z third" > "${STUB_STATE}/log.2"
  printf '%s\n' "Running|||" "Succeeded|||0" > "${STUB_STATE}/state.default"
  run_lib "${handler_code}; edl_follow_pod_logs p1 seen"
  [ "${rc}" -eq 0 ] || { fail "exited ${rc}: ${err}"; return; }
  [ "$(cat "${STUB_STATE}/handled")" = "$(printf '%s\n' first second third)" ] || fail "handled: $(cat "${STUB_STATE}/handled")"
  [ "$(cat "${STUB_STATE}/since-times")" = "2026-10-15T10:00:11.000000002Z" ] || fail "since-time: $(cat "${STUB_STATE}/since-times" 2>/dev/null)"
}

test_the_phase_is_read_again_after_the_pause_before_a_resume() {
  start_test "phase checked after the pause"
  echo "2026-10-15T10:00:01Z one" > "${STUB_STATE}/log.1"
  printf '%s\n' "Running|||" "Succeeded|||0" > "${STUB_STATE}/state.default"
  run_lib "${handler_code}; edl_follow_pod_logs p1 seen"
  [ "${rc}" -eq 0 ] || { fail "exited ${rc}: ${err}"; return; }
  # Every resumed stream must come right after a phase read, never right after a pause, so a pod
  # that ended during the pause is not streamed again.
  awk '/^logs -f/ && n++ && prev !~ /^get pod / { bad = 1 } { prev = $0 } END { exit bad }' "${STUB_STATE}/kubectl.calls" ||
    fail "resumed without reading the phase after the pause: $(calls)"
  [ "$(grep -c '^logs -f' "${STUB_STATE}/kubectl.calls")" -eq 2 ] || fail "streams: $(calls)"
}

test_a_failed_log_stream_does_not_end_a_pipefail_script() {
  start_test "non-zero logs -f"
  echo "2026-10-15T10:00:01Z one" > "${STUB_STATE}/log.1"
  echo 1 > "${STUB_STATE}/logs-exit.1"
  echo "2026-10-15T10:00:02Z two" > "${STUB_STATE}/log.2"
  printf '%s\n' "Running|||" "Failed|||3" > "${STUB_STATE}/state.default"
  run_lib "${handler_code}; edl_follow_pod_logs p1 seen; echo after"
  [ "${rc}" -eq 0 ] || fail "exited ${rc}: ${err}"
  [ "${out}" = after ] || fail "the script did not continue: ${out}"
  [ "$(cat "${STUB_STATE}/handled")" = "$(printf '%s\n' one two)" ] || fail "did not resume: $(cat "${STUB_STATE}/handled")"
}

test_exit_codes_are_reported() {
  start_test "exit code non-zero"
  printf '%s\n' "Running|||" "Failed|||3" > "${STUB_STATE}/state.default"
  run_lib 'edl_wait_for_pod_exit p1'
  [ "${rc}" -eq 0 ] || fail "exited ${rc}: ${err}"
  [ "${out}" = 3 ] || fail "printed ${out}"

  start_test "exit code 0"
  echo "Succeeded|||0" > "${STUB_STATE}/state.default"
  run_lib 'edl_wait_for_pod_exit p1'
  [ "${out}" = 0 ] || fail "printed ${out}"

  start_test "Failed with no exit code"
  echo "Failed|||" > "${STUB_STATE}/state.default"
  run_lib 'edl_wait_for_pod_exit p1'
  [ "${rc}" -eq 0 ] || fail "exited ${rc}: ${err}"
  [ "${out}" = unknown ] || fail "printed ${out}"
}

test_gauges_are_pushed_as_otlp_json_labelled_with_the_kit() {
  start_test "gauge body"
  run_lib 'edl_push_gauges clickhouse-benchmark clickhouse_benchmark_qps 12.5 clickhouse_benchmark_errors abc clickhouse_benchmark_rows_per_second ""'
  [ "${rc}" -eq 0 ] || { fail "exited ${rc}: ${err}"; return; }
  grep -Fqx 'http://10.0.0.5:4318/v1/metrics' "${STUB_STATE}/curl.1" || fail "not sent to the collector: $(cat "${STUB_STATE}/curl.1")"
  local gauges body
  gauges="$(pushed_gauges)"
  for expected in "clickhouse_benchmark_qps bench-ch 12.5" "clickhouse_benchmark_errors bench-ch 0" \
    "clickhouse_benchmark_rows_per_second bench-ch 0"; do
    grep -Fqx "${expected}" <<< "${gauges}" || fail "expected '${expected}', pushed: ${gauges}"
  done
  body="$(awk 'prev == "--data-binary" { print; exit } { prev = $0 }' "${STUB_STATE}/curl.1")"
  [ "$(jq -r '.resourceMetrics[0].resource.attributes[0].value.stringValue' <<< "${body}")" = clickhouse-benchmark ] ||
    fail "wrong service name: ${body}"
}

test_a_failed_push_returns_0() {
  start_test "collector unreachable"
  echo 7 > "${STUB_STATE}/curl-exit"
  run_lib 'edl_push_gauges sysbench sysbench_tps 1; edl_push_gauges sysbench sysbench_tps 2; echo after'
  [ "${rc}" -eq 0 ] || fail "exited ${rc}"
  [ "${out}" = after ] || fail "the script did not continue: ${out}"
  [ "${err}" = "warning: could not push sysbench gauges to http://10.0.0.5:4318/v1/metrics (curl exit 7); the dashboard will not show this run" ] ||
    fail "not one warning on stderr across two failed pushes: ${err}"
}

test_pyroscope_patch_rejects_a_port_that_is_not_a_number() {
  start_test "pyroscope patch with a bad port"
  local bad
  for bad in 8080x "" -1; do
    : > "${STUB_STATE}/kubectl.calls"
    run_lib "edl_patch_pyroscope presto-coordinator coordinator presto lab-1 coordinator 8080 \"${bad}\""
    [ "${rc}" -ne 0 ] || fail "port '${bad}' exited 0"
    [ "${err}" = "edl_patch_pyroscope: '${bad}' is not a port number" ] || fail "message for '${bad}': ${err}"
    grep -q "patch" <<< "$(calls)" && fail "patched with port '${bad}': $(calls)"
  done
}

# The app becomes the pod label easydblab/profile-service, so it must be a valid label value: at most
# 63 characters, alphanumeric at both ends, and only -, _ and . between.
test_pyroscope_patch_takes_only_an_app_that_is_a_label_value() {
  start_test "pyroscope patch app label value"
  local long63 bad good
  long63="a$(printf 'b%.0s' $(seq 61))c"
  for bad in "" -presto presto- .presto "a/b" "has space" "presto\$x" "${long63}d"; do
    : > "${STUB_STATE}/kubectl.calls"
    run_lib "PYROSCOPE_URL=http://10.0.0.5:4040 TENANT=t edl_patch_pyroscope presto-coordinator coordinator '${bad}' lab-1 coordinator"
    [ "${rc}" -ne 0 ] || fail "app '${bad}' exited 0"
    [ "${err}" = "edl_patch_pyroscope: '${bad}' is not a valid Kubernetes label value" ] || fail "message for '${bad}': ${err}"
    grep -q "patch" <<< "$(calls)" && fail "patched with app '${bad}': $(calls)"
  done
  for good in a presto cassandra-easy-stress my_app.v2 "${long63}"; do
    : > "${STUB_STATE}/kubectl.calls"
    run_lib "PYROSCOPE_URL=http://10.0.0.5:4040 TENANT=t edl_patch_pyroscope presto-coordinator coordinator '${good}' lab-1 coordinator"
    [ "${rc}" -eq 0 ] || fail "app '${good}' exited ${rc}: ${err}"
    grep -qF "\"easydblab/profile-service\":\"${good}\"" <<< "$(calls)" || fail "app '${good}' not labelled: $(calls)"
  done
}

test_pyroscope_patch_gives_each_port_a_hostport_and_escapes_the_agent_options() {
  start_test "pyroscope patch body"
  run_lib "PYROSCOPE_URL=http://10.0.0.5:4040 TENANT='a\"b' edl_patch_pyroscope trino-coordinator trino-coordinator trino lab-1 coordinator 8080 9090"
  [ "${rc}" -eq 0 ] || { fail "exited ${rc}: ${err}"; return; }
  local patch
  patch="$(sed -n "s/^patch deployment trino-coordinator --namespace default --type=strategic -p=//p" "${STUB_STATE}/kubectl.calls")"
  [ -n "${patch}" ] || { fail "no patch call: $(calls)"; return; }
  [ "$(jq -c "[.spec.template.spec.containers[0].ports[] | [.containerPort, .hostPort]]" <<< "${patch}")" = "[[8080,8080],[9090,9090]]" ] ||
    fail "ports: $(jq -c "..containers[0].ports" <<< "${patch}")"
  jq -r ".spec.template.spec.containers[0].env[] | select(.name == \"JAVA_TOOL_OPTIONS\") | .value" <<< "${patch}" | grep -qF -- "-Dpyroscope.tenant.id=a\"b " ||
    fail "the tenant was not carried through escaping: ${patch}"
  jq -r ".spec.template.spec.containers[0].env[] | select(.name == \"JAVA_TOOL_OPTIONS\") | .value" <<< "${patch}" | grep -qF -- "-Dpyroscope.labels=cluster=lab-1,component=coordinator" ||
    fail "labels: ${patch}"
}

helm_calls() { cat "${STUB_STATE}/helm.calls" 2>/dev/null; }

# A deployment is gated when it is absent or its pod template lacks the profile-service label (a
# first start that failed before the patch), never when it carries it: those pods would stay
# Pending for good. Each row: the coordinator's state, the worker's, and which are gated.
test_the_install_gates_exactly_the_unpatched_deployments() {
  local row coordinator worker expected component install gated
  for row in "absent absent coordinator,worker" "unlabelled unlabelled coordinator,worker" \
    "labelled labelled -" "labelled absent worker" "unlabelled labelled coordinator"; do
    read -r coordinator worker expected <<< "${row}"
    start_test "install gate (coordinator ${coordinator}, worker ${worker})"
    echo "${coordinator}" > "${STUB_STATE}/deployment.presto-coordinator"
    echo "${worker}" > "${STUB_STATE}/deployment.presto-worker"
    run_lib "edl_helm_upgrade_with_catalogs presto prestodb/presto 0.4.0 '${WORK}/values.yaml' catalog coordinator worker"
    [ "${rc}" -eq 0 ] || { fail "exited ${rc}: ${err}"; continue; }
    install="$(grep '^upgrade --install' <<< "$(helm_calls)")"
    [ -n "${install}" ] || { fail "no install: $(helm_calls)"; continue; }
    for component in coordinator worker; do
      if grep -qF -- "--set-string ${component}.nodeSelector.easydblab/awaiting-profiler-patch=true" <<< "${install}"; then
        gated=yes
      else
        gated=no
      fi
      case ",${expected}," in
        *",${component},"*) [ "${gated}" = yes ] || fail "${component} not gated: ${install}" ;;
        *) [ "${gated}" = no ] || fail "${component} gated: ${install}" ;;
      esac
    done
  done
}

# A kubectl failure other than NotFound is neither "absent" nor "patched": guessing either way runs
# unlabelled pods or holds patched ones back, so the install must not run.
test_a_failed_deployment_read_fails_before_the_install() {
  start_test "install gate read error"
  echo error > "${STUB_STATE}/deployment.presto-coordinator"
  run_lib "edl_helm_upgrade_with_catalogs presto prestodb/presto 0.4.0 '${WORK}/values.yaml' catalog coordinator worker"
  [ "${rc}" -ne 0 ] || fail "exited 0 after kubectl failed"
  grep -qF 'the server is unavailable' <<< "${err}" || fail "kubectl's error not shown: ${err}"
  grep -qF 'presto-coordinator' <<< "${err}" || fail "the deployment is not named: ${err}"
  if grep -q '^upgrade' <<< "$(helm_calls)"; then
    fail "installed after a failed read: $(helm_calls)"
  fi
}

# A gated pod cannot become ready, so the hostPort replace must not wait for it; a patched one is
# replaced as before.
test_the_hostport_replace_is_skipped_only_for_a_gated_deployment() {
  local state
  for state in absent unlabelled; do
    start_test "hostport replace after a gated install (${state})"
    echo "${state}" > "${STUB_STATE}/deployment.presto-coordinator"
    run_lib "edl_helm_upgrade_with_catalogs presto prestodb/presto 0.4.0 '${WORK}/values.yaml' catalog coordinator; edl_replace_hostport_pod app=x presto-coordinator"
    [ "${rc}" -eq 0 ] || { fail "exited ${rc}: ${err}"; continue; }
    if grep -q 'rollout\|delete' <<< "$(calls)"; then
      fail "replaced a gated deployment: $(calls)"
    fi
  done
  start_test "hostport replace after an ungated install"
  run_lib "edl_helm_upgrade_with_catalogs presto prestodb/presto 0.4.0 '${WORK}/values.yaml' catalog coordinator; edl_replace_hostport_pod app=x presto-coordinator"
  [ "${rc}" -eq 0 ] || { fail "exited ${rc}: ${err}"; return; }
  grep -q 'delete pod' <<< "$(calls)" || fail "no replace of a patched deployment: $(calls)"
  grep -q 'rollout status deployment/presto-coordinator' <<< "$(calls)" || fail "no rollout wait: $(calls)"
}

test_pyroscope_patch_lifts_the_install_gate() {
  start_test "pyroscope patch lifts the gate"
  run_lib "PYROSCOPE_URL=http://10.0.0.5:4040 TENANT=t edl_patch_pyroscope presto-worker worker presto lab-1 worker"
  [ "${rc}" -eq 0 ] || { fail "exited ${rc}: ${err}"; return; }
  local patch
  patch="$(sed -n "s/^patch deployment presto-worker --namespace default --type=strategic -p=//p" "${STUB_STATE}/kubectl.calls")"
  [ "$(jq -c '.spec.template.spec.nodeSelector' <<< "${patch}")" = '{"easydblab/awaiting-profiler-patch":null}' ] ||
    fail "gate not removed: ${patch}"
}

test_the_cluster_label_fails_when_cluster_config_has_none() {
  start_test "cluster label"
  run_lib "edl_cluster_label"
  [ "${rc}" -ne 0 ] || fail "exited 0 with no cluster_name"
  case "${err}" in *"cluster-config has no cluster_name"*) ;; *) fail "message: ${err}" ;; esac
}

test_sourcing_changes_no_option_and_defines_only_edl_names() {
  start_test "sourcing is side-effect free"
  (
    PATH="${WORK}/stubs:${PATH}" "${BASH}" -c '
      set -euo pipefail
      # A signal the parent ignores (nohup, a background Gradle run) shows in trap -p before
      # sourcing, so the lib is checked against the traps it started with, not against none.
      before_opts="$(set -o)"; before_traps="$(trap -p)"; before_vars="$(compgen -v | sort)"; before_fns="$( (compgen -A function || true) | sort)"; dir="$PWD"
      . "$1"
      [ "$(set -o)" = "${before_opts}" ] || { echo "set -o changed"; exit 1; }
      [ "$PWD" = "${dir}" ] || { echo "working directory changed"; exit 1; }
      [ "$(trap -p)" = "${before_traps}" ] || { echo "a trap was set: $(trap -p)"; exit 1; }
      new_vars="$(comm -13 <(echo "${before_vars}") <(compgen -v | sort) | grep -v -e "^EDL_" -e "^before_" -e "^dir$" || true)"
      [ -z "${new_vars}" ] || { echo "non-EDL_ variables: ${new_vars}"; exit 1; }
      new_fns="$(comm -13 <(echo "${before_fns}") <(compgen -A function | sort) | grep -v "^edl_" || true)"
      [ -z "${new_fns}" ] || { echo "non-edl_ functions: ${new_fns}"; exit 1; }
    ' _ "${LIB}"
  ) > "${WORK}/out" 2>&1 || fail "$(cat "${WORK}/out")"
}

test_a_script_run_outside_easy_db_lab_says_so() {
  start_test "missing EDL_KIT_LIB"
  (env -u EDL_KIT_LIB "${BASH}" -c '. "${EDL_KIT_LIB:?run this through easy-db-lab, which sets EDL_KIT_LIB}"; echo sourced') \
    > "${WORK}/out" 2>&1 && fail "exited 0"
  grep -q "run this through easy-db-lab, which sets EDL_KIT_LIB" "${WORK}/out" || fail "message: $(cat "${WORK}/out")"
}

test_no_app_node_fails_with_the_message
test_an_app_node_passes
test_overrides_without_a_configmap_pin_to_app_nodes
test_overrides_with_a_configmap_mount_it_in_the_container
test_overrides_reject_names_that_are_not_dns_names
test_resource_names_end_in_a_timestamp_and_labels_name_kit_and_role
test_configmap_missing_file_calls_no_create
test_configmap_empty_file_fails
test_configmap_over_the_size_limit_fails_before_the_cluster
test_configmap_over_the_size_limit_names_the_flag
test_configmap_is_created_with_its_labels_in_one_call
test_active_pods_lists_only_pods_that_have_not_ended
test_a_pod_that_ended_before_it_was_seen_running_returns_at_once
test_each_pull_error_fails_fast_with_reason_message_and_events
test_a_pod_pending_past_the_limit_fails_and_is_described
test_a_failed_get_is_a_retry_not_a_phase
test_a_deleted_pod_fails_every_wait
test_a_cut_stream_resumes_from_the_last_timestamp_while_the_pod_runs
test_the_phase_is_read_again_after_the_pause_before_a_resume
test_a_failed_log_stream_does_not_end_a_pipefail_script
test_exit_codes_are_reported
test_gauges_are_pushed_as_otlp_json_labelled_with_the_kit
test_a_failed_push_returns_0
test_sourcing_changes_no_option_and_defines_only_edl_names
test_a_script_run_outside_easy_db_lab_says_so
test_pyroscope_patch_rejects_a_port_that_is_not_a_number
test_pyroscope_patch_takes_only_an_app_that_is_a_label_value
test_pyroscope_patch_gives_each_port_a_hostport_and_escapes_the_agent_options
test_the_cluster_label_fails_when_cluster_config_has_none
test_the_install_gates_exactly_the_unpatched_deployments
test_a_failed_deployment_read_fails_before_the_install
test_the_hostport_replace_is_skipped_only_for_a_gated_deployment
test_pyroscope_patch_lifts_the_install_gate

echo "kit-lib (${BASH_VERSION}): ${tests_run} tests, ${tests_failed} failed"
[ "${tests_failed}" -eq 0 ]
