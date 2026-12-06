# Workload Runner

## Purpose

Discovers installed workload directories — those holding a `kit.yaml` descriptor — as top-level CLI subcommands, executes their `bin/` scripts with cluster state injected as environment variables, and installs their dashboards after a successful start.
## Requirements
### Requirement: Installed workload dirs are discovered as top-level subcommands
At startup, the CLI SHALL scan `context.workingDirectory` for subdirectories that contain a `kit.yaml` descriptor. Each such directory SHALL be registered as a top-level PicoCLI subcommand whose sub-subcommands are the executable files found in `bin/`.

A `bin/` directory SHALL NOT qualify a directory as an installed kit. Source checkouts, virtualenvs, and unrelated project trees contain one, and treating them as kits registered them as CLI commands.

#### Scenario: Kit dir with kit.yaml discovered
- **WHEN** `./clickhouse/kit.yaml` exists
- **AND** `./clickhouse/bin/start` exists and is executable
- **THEN** `easy-db-lab clickhouse start` is a valid command

#### Scenario: Dir without kit.yaml is not registered
- **WHEN** `./trunk/bin/cassandra` exists and is executable
- **AND** `./trunk/kit.yaml` does not exist
- **THEN** `easy-db-lab trunk` is not registered as a subcommand

#### Scenario: Dir with neither marker is not registered
- **WHEN** `./notes/` exists and contains neither `kit.yaml` nor a `bin/` subdirectory
- **THEN** `easy-db-lab notes` is not registered as a subcommand

#### Scenario: Multiple workloads discovered
- **WHEN** both `./clickhouse/kit.yaml` and `./presto/kit.yaml` exist
- **THEN** both `easy-db-lab clickhouse` and `easy-db-lab presto` are valid subcommands

### Requirement: Workload scripts are executed with cluster state as environment variables
When `easy-db-lab <workload> <script>` is invoked, the CLI SHALL exec the corresponding `bin/<script>` file with the following variables injected as environment variables:

| Variable | Value |
|---|---|
| `CLUSTER_NAME` | `ClusterState.name` |
| `CONTROL_HOST` | Control node public IP |
| `CONTROL_HOST_PUBLIC` | Control node public IP |
| `CONTROL_HOST_PRIVATE` | Control node private IP |
| `DB_NODE_COUNT` | Count of db nodes |
| `APP_NODE_COUNT` | Count of app/stress nodes |
| `BUCKET_NAME` | S3 data bucket |
| `REGION` | AWS region |
| `KUBECONFIG` | Absolute path to the workspace kubeconfig |
| `EASY_DB_LAB_EXEC` | Absolute path to the `easy-db-lab` executable |
| `PATH` | `<workspace>/bin` followed by the inherited `PATH` |
| `STORE_*` | The kit storage contract (see the `typed-install-steps` spec) |

The tool wrappers SHALL be written to `<workspace>/bin` before the script starts. The script SHALL NOT start if the workspace kubeconfig does not exist.

#### Scenario: Env vars injected at exec time
- **WHEN** `easy-db-lab clickhouse start` is run against a cluster with name `my-cluster`
- **THEN** the `start` script receives `CLUSTER_NAME=my-cluster` in its environment

#### Scenario: EASY_DB_LAB_EXEC is set
- **WHEN** `easy-db-lab clickhouse start` is run from a dev installation
- **THEN** `EASY_DB_LAB_EXEC` resolves to the `bin/easy-db-lab` path under `easydblab.apphome`

#### Scenario: Script exit code propagated
- **WHEN** the invoked script exits with a non-zero code
- **THEN** the CLI process exits with the same code

#### Scenario: Script gets the wrappers and an absolute kubeconfig
- **WHEN** `easy-db-lab <workload> <script>` runs
- **THEN** the script's `KUBECONFIG` is an absolute path to a file that exists
- **AND** the first entry of its `PATH` is `<workspace>/bin`

### Requirement: WorkloadRunner installs dashboards after start completes
When the `start` script exits successfully, the runner SHALL scan `<workload>/dashboards/` for `*.json` files and install each one via the Grafana dashboard API. This logic is handled by the runner, not the shell script. The `dashboards/` loop SHALL be removed from `start.sh.template` for all workloads.

#### Scenario: Dashboards installed automatically after start
- **WHEN** `easy-db-lab clickhouse start` is run and `./clickhouse/dashboards/` contains JSON files
- **THEN** each dashboard is installed via Grafana API after the start script exits successfully

#### Scenario: No dashboards dir — no error
- **WHEN** `easy-db-lab presto start` is run and `./presto/dashboards/` does not exist
- **THEN** the runner completes normally without error

#### Scenario: Start script fails — dashboards not installed
- **WHEN** the `start` script exits with a non-zero code
- **THEN** dashboard installation is skipped and the exit code is propagated

### Requirement: Discovered workloads appear in --help output
Workload subcommands registered from the working directory SHALL appear in the top-level `easy-db-lab --help` output alongside static commands.

#### Scenario: Help lists discovered workload
- **WHEN** `./clickhouse/kit.yaml` exists and `easy-db-lab --help` is run
- **THEN** `clickhouse` appears in the command listing

#### Scenario: Help omits a bin/-only directory
- **WHEN** `./trunk/bin/cassandra` exists and is executable, `./trunk/kit.yaml` does not exist, and `easy-db-lab --help` is run
- **THEN** `trunk` does not appear in the command listing

### Requirement: Filesystem kit discovery has a single source of truth
Every part of the CLI that reports which kits are installed on disk SHALL determine that from one shared implementation. No call site SHALL carry its own copy of the rule.

This covers at least dynamic subcommand registration and the `=== KITS ===` section of `easy-db-lab status`, so the two read one discovery rule. Registration MAY still drop a discovered kit afterwards — on a name collision with a core command, or when building its command group fails — so the two listings are not guaranteed identical.

#### Scenario: status lists only directories holding kit.yaml
- **WHEN** the working directory holds `./clickhouse/kit.yaml` and an executable `./trunk/bin/cassandra` with no `./trunk/kit.yaml`
- **AND** `easy-db-lab status` runs
- **THEN** the `=== KITS ===` section lists `clickhouse` and does not list `trunk`

#### Scenario: status omits the KITS section when nothing qualifies
- **WHEN** the working directory holds only directories with a `bin/` and no `kit.yaml`
- **AND** `easy-db-lab status` runs
- **THEN** no `=== KITS ===` section is printed

#### Scenario: Both listings agree
- **WHEN** the discovery rule changes
- **THEN** subcommand registration and the `status` listing change together, because both read the same implementation

