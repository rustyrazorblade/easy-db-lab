# bin/ Scripts

## easy-db-lab

The local-development CLI entrypoint. It does **not** launch the JVM itself — it delegates to the Gradle-generated start script (`build/install/easy-db-lab/bin/easy-db-lab`), which is the single source of truth for the classpath, the OTel java agent, and `easydblab.apphome`/`easydblab.version` (#727). Build it first with `./gradlew installDist`, which also builds the `target-api` and `target-aws` jars the start script puts on the classpath. This wrapper only layers on dev-only conveniences: `.env` loading (gitignored; shell env always wins), a log directory (`EASY_DB_LAB_LOG_DIR`, defaulting to `${EASY_DB_LAB_USER_DIR:-~/.easy-db-lab}/logs` like the packaged logback, never the current directory), and passing extra JVM options through the generated script's `EASY_DB_LAB_OPTS` hook.

## Other scripts

- `create-release` — cuts a release of the main repo with `gh`; nothing happens until the release is confirmed.
- `diagnose-error` — decodes an AWS "encoded authorization failure" message (`aws sts decode-authorization-message`).
- `set-policies` (with `set-policies.test.sh`, `./gradlew testSetPolicies`) — creates the managed easy-db-lab IAM policies and attaches them to a user, group or role. It checks every policy is one JSON document whose ARNs name the `--profile` account, before changing anything, and succeeds only once all five are attached.
- `eks-leak-check <cluster-id> <vpc-id> [workspace-dir]` (with `eks-leak-check.test.sh`, `./gradlew testEksLeakCheck`) — read-only check, run by hand after an EKS `down`, that nothing of the cluster is left in AWS (cluster, node group, launch template, roles, VPC and what EKS made in it) or in the workspace. It prints one `ok` or `LEAK` line per check and exits 1 on any leak; a read that fails, or a describe that fails other than NotFound, is a leak.
- `export-workload-metrics` (with `metrics-catalog.jq` and `export-workload-metrics.test.sh`) — exports a running kit's metric series to `metrics-catalog.json`; see `docs/development/kits.md`.
- `state-json.sh` (with `state-json.test.sh`, `./gradlew testStateJsonReaders`) — the readers of `state.json` that `setup-spark-cluster`, `test-spark-bulk-writer-s3-iam` and `export-workload-metrics` source. Every `jq` path into `state.json` from a `bin/` script lives here, and the test runs each one on the 4b golden fixtures, so a key that moves in the Kotlin model fails the test. The region and EMR readers fall back to the pre-4b paths for a file no command has saved since 4b, tested on the pre-4b golden fixtures; the fallbacks go with `LegacyTargetRead`.
- `setup-spark-cluster`, `spark-bulk-write`, `test-local-bulk-writer`, `test-spark-bulk-writer-s3-iam` — Spark bulk-writer helpers. `test-spark-bulk-writer-s3-iam` provisions a cluster; run it by hand only.

There is no test runner in `bin/`. Lab test plans run through the `/easy-db-lab:plan` and
`/easy-db-lab:run` skills, and branch verification through `/agent-test`, each in its own workspace
under `clusters/`. The repository root can never be a workspace: `init` refuses a directory that
already has a `bin/`.
