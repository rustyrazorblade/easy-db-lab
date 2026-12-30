#!/bin/sh
#
# Runs src/test/shell/run-under-bash-3.2.sh inside the `bash:3.2` image, pinned by tag, which is
# the macOS bash that kit scripts and bin/ scripts can run under. The CI `bash-3-2` job and
# docs/development/kits.md both call this script, so they cannot differ. The repository is mounted
# read-only, the tools the tests need are installed (never skipped), /bin/bash is linked to the
# image's bash, and the tests run as a non-root user, as on a runner.
#
# Usage: sh src/test/shell/run-bash-3.2-in-docker.sh

set -eu

repo="$(cd "$(dirname "$0")/../../.." && pwd)"

docker run --rm -v "${repo}:/src:ro" -w /src bash:3.2 sh -c '
  apk add --no-cache jq gawk coreutils dash grep sed findutils yq-go &&
  ln -s /usr/local/bin/bash /bin/bash &&
  adduser -D tester &&
  su tester -c "bash src/test/shell/run-under-bash-3.2.sh"'
