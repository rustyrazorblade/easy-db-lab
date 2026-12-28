#!/bin/sh
#
# Runs the shell tests that cover scripts run on the operator's machine under the bash that runs
# this script, and prints which tests failed. CI (the `bash-3-2` job in pr-checks.yml) runs it
# inside the pinned `bash:3.2` image, because kit scripts and the bin/ scripts run on the operator's
# machine, where `#!/usr/bin/env bash` can be the macOS bash 3.2, and ubuntu runners and the EC2
# test servers have bash 5 only. A test runs the scripts it checks with "$BASH", so the bash running
# the test is the bash under test.
#
# The set is every `*.test.sh` in src/test/shell/ except compactor-gate-busybox (it starts its own
# container), plus the three bin/ tests: bin/set-policies, bin/export-workload-metrics and
# bin/state-json. A new test in src/test/shell/ is covered by adding it there. The packer/ and
# .github/cassandra-image/ tests are left out: those scripts run on Ubuntu nodes and CI runners,
# which have bash 5, never on the operator's machine.
#
# Needs bash, jq, awk, dash, mikefarah yq and GNU coreutils on PATH. In the bash:3.2 image (Alpine) install them
# first, and link /bin/bash to the image's bash for the `#!/bin/bash` scripts:
#   apk add --no-cache jq gawk coreutils dash grep sed findutils yq-go && ln -s /usr/local/bin/bash /bin/bash
# Run it as a non-root user: a test that makes a directory unreadable is not stopped by root.
#
# Usage, from the repository root: bash src/test/shell/run-under-bash-3.2.sh

set -u

cd "$(dirname "$0")/../../.." || exit 1

echo "Running the shell tests under bash $(bash -c 'echo "$BASH_VERSION"')"

failed=""
for test in src/test/shell/*.test.sh bin/set-policies.test.sh bin/export-workload-metrics.test.sh bin/state-json.test.sh; do
  case "${test}" in
    */compactor-gate-busybox.test.sh) continue ;;
  esac
  echo "=== ${test}"
  if ! bash "${test}"; then
    failed="${failed} ${test}"
  fi
done

if [ -n "${failed}" ]; then
  echo "FAILED under bash $(bash -c 'echo "$BASH_VERSION"'):${failed}" >&2
  exit 1
fi
echo "All shell tests passed under bash $(bash -c 'echo "$BASH_VERSION"')"
