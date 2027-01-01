#!/usr/bin/env bash
#
# Unit tests for bin/eks-leak-check.
#
# The check must never say `ok` for a resource it did not show gone. The tagging API lists a
# resource for a while after it is deleted, so the check describes each one it lists: NotFound
# shows it gone, an answer shows it left, and any other failure (refused, expired credentials)
# proves nothing and counts as a leak. A list call that fails is a leak too.
#
# A stub aws on PATH answers every list with nothing, the tagging API with one ARN, and the
# describe of that ARN as the case says. No AWS account, no network. The script runs under
# "$BASH", the bash running this test; run-with-bashes.sh runs it again under the macOS
# /bin/bash 3.2.
#
# Run directly:  sh src/test/shell/run-with-bashes.sh bin/eks-leak-check.test.sh
# Or via gradle: ./gradlew testEksLeakCheck

set -uo pipefail

SCRIPT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/eks-leak-check"
CLUSTER_ID="0123abcd-1111-2222-3333-444455556666"
VPC_ID="vpc-0abc"

tests_run=0
tests_failed=0
WORK=""
trap 'rm -rf "${WORK}"' EXIT

fail() {
  echo "FAIL: $1"
  tests_failed=$((tests_failed + 1))
}

# Sets up ${WORK}: an empty workspace, and a stub aws that reads ${WORK}/aws:
#   arn         the ARN the tagging API lists for the ClusterId tag
#   describe    how a describe of one resource answers: exists, gone, denied, or
#               denied-says-notfound (a refusal whose text, not its code, says NotFound)
#   list-error  when present, iam list-roles prints it to stderr and exits 254
setup() {
  [ -n "${WORK}" ] && rm -rf "${WORK}"
  WORK="$(mktemp -d)"
  mkdir -p "${WORK}/stubs" "${WORK}/aws" "${WORK}/workspace"
  cat > "${WORK}/stubs/aws" <<EOF
#!/usr/bin/env bash
STATE="${WORK}/aws"
EOF
  cat >> "${WORK}/stubs/aws" <<'EOF'
EMPTY='{"clusters":[],"LaunchTemplates":[],"AutoScalingGroups":[],"Roles":[],"Vpcs":[],"Subnets":[],"SecurityGroups":[],"NetworkInterfaces":[],"Reservations":[],"Volumes":[],"ResourceTagMappingList":[]}'
args=" $* "
case "$args" in
  *" iam list-roles "*)
    if [ -f "$STATE/list-error" ]; then cat "$STATE/list-error" >&2; exit 254; fi
    echo "$EMPTY" ;;
  *" get-resources "*)
    case "$args" in
      *"Key=ClusterId,"*) printf '{"ResourceTagMappingList":[{"ResourceARN":"%s","Tags":[]}]}\n' "$(cat "$STATE/arn")" ;;
      *) echo "$EMPTY" ;;
    esac ;;
  *" --vpc-ids "*|*" eks describe-cluster "*|*" iam get-role "*)
    case "$(cat "$STATE/describe")" in
      exists) echo '{"Vpcs":[{"VpcId":"vpc-0abc"}],"cluster":{},"Role":{}}' ;;
      gone)
        case "$args" in
          *" eks "*) echo "An error occurred (ResourceNotFoundException) when calling the DescribeCluster operation" >&2 ;;
          *" iam "*) echo "An error occurred (NoSuchEntity) when calling the GetRole operation" >&2 ;;
          *) echo "An error occurred (InvalidVpcID.NotFound) when calling the DescribeVpcs operation" >&2 ;;
        esac
        exit 254 ;;
      denied) echo "An error occurred (UnauthorizedOperation) when calling the operation: not authorized" >&2; exit 254 ;;
      denied-says-notfound)
        echo "An error occurred (AccessDenied) when calling the operation: not authorized; NotFound is not a code here" >&2
        exit 254 ;;
    esac ;;
  *) echo "$EMPTY" ;;
esac
EOF
  chmod +x "${WORK}/stubs/aws"
}

# Runs the check against the stub; sets OUTPUT and RC.
run_check() {
  OUTPUT="$(PATH="${WORK}/stubs:${PATH}" AWS_REGION=us-west-2 "$BASH" "${SCRIPT}" "${CLUSTER_ID}" "${VPC_ID}" "${WORK}/workspace" 2>&1)"
  RC=$?
}

# One case: the resource the tagging API lists, how its describe answers, the exit code wanted,
# and the text the output must hold.
check_case() {
  local arn="$1" describe="$2" want_rc="$3" want_text="$4"
  tests_run=$((tests_run + 1))
  setup
  echo "$arn" > "${WORK}/aws/arn"
  echo "$describe" > "${WORK}/aws/describe"
  run_check
  if [ "$RC" -ne "$want_rc" ]; then
    fail "$arn, describe $describe: exit $RC, want $want_rc; output: $OUTPUT"
  elif ! grep -qF -- "$want_text" <<<"$OUTPUT"; then
    fail "$arn, describe $describe: output lacks '$want_text'; output: $OUTPUT"
  fi
}

VPC_ARN="arn:aws:ec2:us-west-2:123456789012:vpc/vpc-0abc"
CLUSTER_ARN="arn:aws:eks:us-west-2:123456789012:cluster/edl-eks-lab-0123abcd"
ROLE_ARN="arn:aws:iam::123456789012:role/edl-eks-0123abcd-node"

for arn in "$VPC_ARN" "$CLUSTER_ARN" "$ROLE_ARN"; do
  check_case "$arn" gone 0 "No leaks"
  check_case "$arn" exists 1 "LEAK tagged resources ClusterId=${CLUSTER_ID}: ${arn}"
  check_case "$arn" denied 1 "${arn} (could not check: An error occurred (UnauthorizedOperation)"
  check_case "$arn" denied-says-notfound 1 "${arn} (could not check: An error occurred (AccessDenied)"
done

tests_run=$((tests_run + 1))
setup
echo "$VPC_ARN" > "${WORK}/aws/arn"
echo gone > "${WORK}/aws/describe"
echo "An error occurred (ExpiredToken) when calling the ListRoles operation" > "${WORK}/aws/list-error"
run_check
if [ "$RC" -ne 1 ] || ! grep -qF "LEAK IAM roles edl-eks-0123abcd-cluster and edl-eks-0123abcd-node: could not check: An error occurred (ExpiredToken)" <<<"$OUTPUT"; then
  fail "a list call that fails: exit $RC, want 1 and a LEAK line; output: $OUTPUT"
fi

echo "eks-leak-check: ${tests_run} run, ${tests_failed} failed"
[ "${tests_failed}" -eq 0 ]
