# Typed Install Steps

## Purpose

Defines a declarative, typed step model for kit lifecycle phases (`install`, `start`, `stop`, `uninstall`) in `kit.yaml`, covering common Kubernetes installation patterns, cluster-state variable interpolation, per-phase collision detection, dashboard registration, and event-reported failure handling.
## Requirements
### Requirement: kit.yaml declares lifecycle phases as typed step sequences
`kit.yaml` SHALL support four optional top-level lifecycle keys (`install`, `start`, `stop`,
`uninstall`), each containing an ordered list of typed steps. Each step SHALL have a `type`
discriminator field that determines its behavior and required fields.

#### Scenario: Lifecycle phases parsed from kit.yaml
- **WHEN** `kit.yaml` contains an `install` key with a list of typed steps
- **THEN** the CLI parses each step into the corresponding `InstallStep` subtype
- **AND** unknown `type` values cause a parse error (fail fast)

#### Scenario: Lifecycle phases are optional
- **WHEN** `kit.yaml` omits the `stop` phase
- **THEN** `easy-db-lab <kit> stop` falls back to the `bin/stop.sh` script if present
- **AND** if neither a `stop` phase nor a `bin/stop.sh` exists, the command fails with a clear error

### Requirement: Step types cover common K8s kit installation patterns
The CLI SHALL support the following step types:

| Type | Purpose |
|---|---|
| `helm-repo` | Add/update a Helm chart repository |
| `helm` | Install or upgrade a Helm release |
| `helm-uninstall` | Remove a Helm release |
| `namespace` | Create a Kubernetes namespace (idempotent) |
| `manifest` | Render a `.template` file and apply via K8s API |
| `manifest-url` | Apply a manifest from a remote URL |
| `kustomize` | Apply a kustomize overlay via `kubectl apply -k` |
| `wait` | Wait for a K8s resource to reach a condition |
| `delete` | Delete a K8s resource |
| `platform-pvs` | Create local PersistentVolumes via the platform service |
| `configmap` | Create or update a ConfigMap |
| `label` | Add labels to cluster nodes |
| `exec` | Run a command inside a running pod |
| `store-absent` | Fail the phase when an object exists in the kit's storage (`location: data` or `backups`, a `path`, a `hint`) |
| `shell` | Execute a shell command (escape hatch) |

#### Scenario: Helm step installs a chart
- **WHEN** a step with `type: helm` is executed
- **THEN** the CLI adds the repo (if not present), then runs `helm upgrade --install` on the control node via SSH

#### Scenario: Wait step polls until condition is met or times out
- **WHEN** a step with `type: wait` specifies `condition: Ready` and `timeout: 300s`
- **THEN** the CLI polls the named K8s resource until the condition is met or the timeout elapses
- **AND** timeout is reported as a failure with the last observed status

#### Scenario: Delete step is idempotent
- **WHEN** a step with `type: delete` targets a resource that does not exist
- **THEN** the step succeeds (equivalent to `--ignore-not-found`)

#### Scenario: store-absent step refuses an existing object

- **GIVEN** a `store-absent` step with `location: backups` and `path: "${BACKUP_NAME}/.backup"`
- **WHEN** the object exists under the kit's backup location
- **THEN** the CLI checks the store itself, with no cloud CLI, and the step fails with the object's URI followed by the step's `hint`
- **AND** no later step of the phase runs

#### Scenario: store-absent step passes when the object is absent

- **WHEN** the object a `store-absent` step names does not exist in its location
- **THEN** the step succeeds, even when the same path exists in the kit's other location

#### Scenario: Shell step executes as escape hatch
- **WHEN** a step with `type: shell` is declared
- **THEN** the specified command is executed in a subshell with cluster state variables injected as environment variables

### Requirement: Step fields support `${VAR}` interpolation from cluster state
String fields in step definitions SHALL support `${VAR}` substitution using the same variable map
as `TemplateVariables.toMap()` (e.g., `${CLUSTER_NAME}`, `${CONTROL_NODE_IP}`, `${DB_NODE_COUNT}`).

#### Scenario: Cluster name interpolated in Wait step name field
- **WHEN** a `wait` step declares `name: "${CLUSTER_NAME}-scylladb"`
- **THEN** the CLI substitutes the actual cluster name before issuing the K8s watch
- **AND** the literal string is used if cluster state is unavailable (no substitution error)

#### Scenario: Unresolved variable emits warning
- **WHEN** a step field contains `${UNKNOWN_VAR}` with no matching cluster state key
- **THEN** the CLI emits a warning event and uses the literal string

### Requirement: kit.yaml declares kit version and dashboard files
`kit.yaml` SHALL support:
- A top-level `version` field (string) identifying the kit version being installed
- A top-level `dashboards` list of objects with `path` and optional `name` fields

Dashboards SHALL be installed into Grafana automatically after the `start` phase completes
successfully, replacing the hardcoded directory scan the kit phase runner used before.

If a kit dashboard cannot be installed — the dashboard files or the tenant listing cannot be read
or rendered, a declared dashboard file is missing, or Grafana rejects the install — `start` SHALL
emit a typed event that names the kit, the dashboard and the reason, and SHALL exit non-zero. It
SHALL NOT only log a warning. This applies to every kit.

#### Scenario: Dashboards installed after successful start
- **WHEN** `kit.yaml` declares a `dashboards` list and `easy-db-lab <kit> start` exits
  successfully
- **THEN** each listed dashboard JSON file is installed into Grafana via `GrafanaDashboardService`

#### Scenario: Dashboards skipped after failed start
- **WHEN** any step in the `start` phase fails
- **THEN** dashboard installation is skipped and the failure is reported

#### Scenario: Grafana rejects a dashboard
- **WHEN** every `start` step succeeds but Grafana rejects a kit dashboard install
- **THEN** `start` emits a typed dashboard-install-failed event that names the kit and the dashboard
- **AND** `start` exits non-zero

#### Scenario: Dashboards cannot be read
- **WHEN** every `start` step succeeds but the kit's dashboard files or the tenant listing cannot be read or rendered
- **THEN** `start` emits a typed event that names the kit, its dashboards and the reason
- **AND** `start` exits non-zero

### Requirement: Collision detection is configurable per phase
`collision-check` in `kit.yaml` SHALL accept either a boolean or a map of phase names to booleans. Only the `install` and `start` phases have a collision check; any other key, or a non-boolean value, SHALL be rejected when `kit.yaml` loads. `true` SHALL guard both `install` and `start`; `false` SHALL guard neither; a map SHALL guard exactly the phases set to `true`. The `install` guard SHALL fail the install with a non-zero exit and an error-worded `CollisionDetected` event when the kit's scaffold already exists, unless `--force` is given. The `start` guard SHALL check the cluster for the kit's running workload (selected by its `runtime` block) before any start step runs, and SHALL fail with a non-zero exit and a `Kit.CollisionDetected` event naming what it found. After a successful `stop` of a kit whose `start` is guarded, the CLI SHALL wait until the kit's workload is gone, so an immediate `start` is not refused; if it does not go within the timeout, `stop` SHALL fail with a `Kit.StopIncomplete` event naming what is left.

#### Scenario: Top-level boolean guards install and start
- **WHEN** `collision-check: true` is set at the top level and the kit is already installed and running
- **THEN** a second install fails with a non-zero exit and `CollisionDetected`
- **AND** `start` fails with a non-zero exit and `Kit.CollisionDetected` before any start step runs

#### Scenario: Per-phase collision check
- **WHEN** `collision-check: {start: true, install: false}` is set
- **THEN** the `start` phase checks for collision; a second install succeeds

#### Scenario: Unknown phase is rejected
- **WHEN** `collision-check: {uninstall: true}` is set
- **THEN** loading `kit.yaml` fails with an error naming the unsupported phase

#### Scenario: Stop then start
- **WHEN** a collision-checked kit is stopped and started again immediately
- **THEN** `stop` returns only after the kit's workload is gone AND the `start` is not refused

### Requirement: Helm step values reach helm without a file
The `values` field of a `helm` step SHALL be a flat string map, passed to helm as
`--set key=value`. A `values-file` SHALL reach helm on stdin through `--values -`; no file is
written on either machine.

#### Scenario: Inline values passed to helm
- **WHEN** a `helm` step declares `values` as a map of strings
- **THEN** the CLI passes each entry to `helm upgrade --install` as `--set key=value`

#### Scenario: Values file sent on stdin
- **WHEN** a `helm` step declares `values-file`
- **THEN** the CLI sends the file's contents as the stdin of `helm upgrade --install --values -`
  AND writes no values file on the control node

### Requirement: Step execution failures stop the phase and are reported as events
When any step in a phase fails, the CLI SHALL stop executing remaining steps in that phase,
emit a `Event.Kit.StepFailed` event with the step type and error detail, and exit with a
non-zero exit code.

#### Scenario: Step failure aborts remaining steps
- **WHEN** step 2 of 4 in the `install` phase fails
- **THEN** steps 3 and 4 are not executed
- **AND** an error event is emitted identifying the step type, phase, and kit name

### Requirement: Helm operations execute on the control node via SSH
`helm-repo`, `helm`, and `helm-uninstall` steps SHALL execute helm through `ClusterTooling`, which runs it on the control node, so the local machine does not need helm installed.  `name` and `url` of a `helm-repo` step accept `${VAR}` interpolation, like the other helm steps.

#### Scenario: No local helm required
- **WHEN** a user runs `easy-db-lab install scylladb` with helm steps
- **THEN** the CLI connects to the control node and runs helm there
- **AND** the local machine does not need helm installed

### Requirement: Kit shell steps run with the workspace tool wrappers and an absolute kubeconfig

Every kit `type: shell` step, in `install:` and in lifecycle phases, MUST run with:

- `<workspace>/bin` first on `PATH`, ahead of the `PATH` it inherited, with the tool wrappers written before the step starts;
- `KUBECONFIG` set to the absolute path of the workspace kubeconfig.

The step MUST fail before it starts if the workspace kubeconfig does not exist. The workspace kubeconfig MUST be used as it is: no temporary or proxied copy of it is made. The `__KUBECONFIG__` template variable is the same absolute path of the workspace kubeconfig. A packaged kit script MUST NOT write that path into its text: it MUST use the `KUBECONFIG` the CLI sets for its process, and a script that exports it MUST use `export KUBECONFIG="${KUBECONFIG:?run this through easy-db-lab, which sets KUBECONFIG}"`, so a moved or renamed workspace still reaches its own cluster and a path holding `"` or `$` cannot break the script.

#### Scenario: kubectl in an install shell step

- **GIVEN** a running cluster and a kit whose install shell step runs `kubectl get ns`
- **WHEN** the user runs `easy-db-lab kit install` for that kit
- **THEN** the command succeeds and `kit install` exits 0

#### Scenario: KUBECONFIG is absolute in install and phase steps

- **WHEN** any kit shell step runs, in install or in a phase
- **THEN** its `KUBECONFIG` is an absolute path to a file that exists

#### Scenario: Wrappers come first on PATH

- **WHEN** any kit shell step runs
- **THEN** the first entry of its `PATH` is `<workspace>/bin`
- **AND** the rest is the `PATH` the CLI inherited

#### Scenario: Missing kubeconfig fails the step

- **GIVEN** a workspace with no `kubeconfig` file
- **WHEN** a kit shell step is about to run
- **THEN** the step fails with a message naming the missing file and does not start

#### Scenario: No temporary kubeconfig

- **GIVEN** a SOCKS cluster with a recorded port
- **WHEN** a kit phase or install shell step runs
- **THEN** no temporary kubeconfig copy is created
- **AND** the workspace kubeconfig is unchanged

### Requirement: Kits reach object storage only through the STORE variables

Every kit process (shell steps, phase scripts, hooks), every typed step (`${STORE_URL}`) and every kit template (`__STORE_URL__`) SHALL receive the kit storage contract for that kit: `STORE_SCHEME`, `STORE_BUCKET`, `STORE_PREFIX`, `STORE_URL`, `STORE_BACKUP_BUCKET`, `STORE_BACKUP_PREFIX`, `STORE_BACKUP_URL`, `STORE_ENDPOINT`, `STORE_REGION` and `STORE_CREDENTIALS`. The cluster's provider adapter (`KitStore`) SHALL fill them from provider-neutral locations: the kit's data location is `<data bucket>/<kit>/` (the account bucket when the cluster has no data bucket), and its backup location is `<account bucket>/<kit>-backups/`, outside every cluster prefix. A kit arg SHALL NOT take one of these names. A kit arg default that names a STORE variable (`${STORE_PREFIX}data`) SHALL resolve to the value for the installed instance. No packaged kit SHALL call a cloud's storage CLI (`aws s3`) or write a cloud URI scheme (`s3://`).

On AWS, `STORE_SCHEME` is `s3`, each URL is a virtual-hosted bucket URL in its bucket's own region (`https://<bucket>.s3.<bucket region>.amazonaws.com/<prefix>`), `STORE_ENDPOINT` and `STORE_REGION` are the data bucket's region (`https://s3.<region>.amazonaws.com`), and `STORE_CREDENTIALS` is `node-identity`: the node's instance role, with no key passed. The data bucket is in the cluster's region; the account bucket may be in another, so `up` records its region in the cluster state (`accountBucketRegion`) and rendering the variables makes no call to S3. Before `init` records the region or a bucket, a URL or endpoint that needs it is empty.

#### Scenario: Every kit process gets the contract

- **WHEN** any kit process starts
- **THEN** its environment holds every STORE variable with the provider's value for that kit

#### Scenario: Backup location outlives the cluster on AWS

- **GIVEN** a cluster in region `C` whose account bucket `A` is in region `R`
- **WHEN** a kit named `K` runs
- **THEN** `STORE_BACKUP_URL` is `https://A.s3.R.amazonaws.com/K-backups/`

#### Scenario: An install default names the instance's store

- **GIVEN** a kit `K` whose arg defaults to `${STORE_PREFIX}data`
- **WHEN** it is installed as instance `K-x` without that arg
- **THEN** the arg is `K-x/data`

#### Scenario: No packaged kit names a cloud store

- **WHEN** the packaged kits are built
- **THEN** no kit file contains `aws s3`, `s3://`, an `amazonaws.com` host built from a kit variable, or the `BUCKET_NAME` or `ACCOUNT_BUCKET` variable
