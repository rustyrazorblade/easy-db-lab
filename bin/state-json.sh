# shellcheck shell=bash
#
# Readers of a workspace's state.json, sourced by the bin/ scripts that need a value from it.
#
# Each function takes the path to state.json and prints one value, or "null" when the file does not
# record it. Every jq path into state.json lives here, so bin/state-json.test.sh checks each one
# against the files easy-db-lab writes (src/test/resources/.../configuration/golden/4b/).
#
# The region and the AWS fields are under "target" (#1270): the region is the target's location's,
# and EMR is in the target's infrastructure. A file written before 4b has no "target" until a
# command saves it (LegacyTargetRead never writes), so these readers fall back to its paths, in
# LegacyTargetRead's order; the fallbacks are deleted with it.

# The cluster's region, which is also its datacenter name. A pre-4b file reads initConfig's region;
# one with a null or missing initConfig (the legacy partial-flush-state.json fixture) reads the infrastructure's.
state_region() {
    jq -r '.target.location.region // (if .initConfig == null then .infrastructure.region else .initConfig.region end)' "$1"
}

# The private IPs of the database nodes, comma separated.
state_db_private_ips() {
    jq -r '[.hosts.Database[]?.privateIp] | join(",")' "$1"
}

# The id of the cluster's EMR cluster.
state_emr_cluster_id() {
    jq -r '.target.infrastructure.emrCluster.clusterId // .emrCluster.clusterId' "$1"
}

# The state of the cluster's EMR cluster.
state_emr_state() {
    jq -r '.target.infrastructure.emrCluster.state // .emrCluster.state' "$1"
}

# The account bucket.
state_s3_bucket() {
    jq -r '.s3Bucket' "$1"
}

# The cluster's data bucket.
state_data_bucket() {
    jq -r '.dataBucket' "$1"
}

# The cluster's observability tenant; a state written before tenants existed is the default tenant.
state_tenant() {
    jq -r '.initConfig.tenant // "default"' "$1"
}
