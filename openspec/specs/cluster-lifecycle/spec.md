# Cluster Lifecycle

## Purpose

Manages the full lifecycle of lab environments: initialization, provisioning, teardown, and status.
## Requirements
### Requirement: Cluster Initialization

The system MUST allow users to initialize a cluster configuration specifying a name and node counts.

The workspace's `bin/` directory belongs to easy-db-lab, which writes its tool wrappers there. `init` MUST fail with a clear message, and write nothing, when the directory already has a `bin/` (a file or a directory). The message says that the directory already has a `bin/`, that easy-db-lab needs `bin/` for its tool wrappers, and to use a new, empty directory as the workspace (for example under `clusters/`). This also keeps a source checkout or a project directory from being used as a workspace. With `--clean`, the check runs after the cleanup.

#### Scenario: Initialize a new cluster

- **GIVEN** a configured AWS profile
- **WHEN** a user initializes a cluster with a name and node count
- **THEN** cluster configuration is created and persisted locally.

#### Scenario: Re-initialize with different parameters

- **GIVEN** an initialized cluster
- **WHEN** the user re-initializes with different parameters
- **THEN** the configuration is updated.

#### Scenario: init refuses a directory that already has bin/

- **GIVEN** a directory that already has a `bin/` file or directory
- **WHEN** the user runs `init`
- **THEN** `init` fails with a message that names `bin/` and asks for a new, empty directory
- **AND** no file is written

#### Scenario: init refuses the source checkout

- **WHEN** the user runs `init` at the root of a source checkout
- **THEN** `init` fails because the checkout has a `bin/`, and writes nothing

#### Scenario: init --clean in a workspace whose bin/ holds only wrappers

- **GIVEN** a workspace whose `bin/` holds only the tool wrappers and their marker
- **WHEN** the user runs `init --clean`
- **THEN** the cleanup removes the wrappers, the marker, and the empty `bin/`, and `init` succeeds

`init --clean` MUST ask AWS whether the workspace's cluster has live infrastructure before it deletes anything, because it deletes `state.json`, the only local record of the cluster's VPC. It finds the cluster the way `down` does: from the VPC ID in the cluster state, through the same discovery as `down --dry-run` (the whole VPC, or only the cluster's `ClusterId`-tagged resources when the VPC came from `init --vpc`). A VPC that still holds any resource counts as live. When the lookup itself fails, `init --clean` MUST fail and delete nothing.

#### Scenario: init --clean refuses while the cluster has live infrastructure

- **GIVEN** a workspace whose cluster state records a VPC that still holds instances or other resources in AWS
- **WHEN** the user runs `init --clean`
- **THEN** `init` fails with `Setup.CleanRefusedLiveInfrastructure`, which names the VPC and the instances and tells the user to run `down` first
- **AND** no local file is deleted

#### Scenario: init --clean proceeds when AWS shows no infrastructure

- **GIVEN** a workspace whose cluster state records a VPC that AWS shows empty or gone, or records no VPC
- **WHEN** the user runs `init --clean`
- **THEN** the cleanup runs and `init` proceeds as before

### Requirement: The cluster state records its target

`init` MUST record the cluster's target in `state.json`: its destination's location, and later what `up` created (`target.infrastructure`). The target MUST NOT record a profile name: a profile name is local to a machine, and `state.json` is backed up. The location MUST be the only place the state records the region; the init settings and the network record none. Each location, infrastructure and target init settings MUST be written with a `type` key, and a load MUST fail, naming the type and the file, when no target registers that type or the `type` is missing. For an unregistered location, infrastructure or target init settings type, the message MUST name the field and list the types this version knows: `cannot read target.location: this version does not know target type 'gcp'. Known types: aws`. A `target.profile` key that an earlier release wrote MUST be ignored.

A workspace's profile MUST never change. A directory is bound when its `state.local.json` names a profile, the profile it was set up with: another profile can be another account. Three commands bind an unbound directory that holds no `state.json`: `init`, `profile use <name>` and a VPC restore. Nothing MAY replace a binding, with or without a `state.json`: each binder MUST refuse a directory bound to another profile, naming both profiles, and MUST leave a directory bound to the same profile as it was. `state.local.json` MUST be created only when no entry has its name (create-new, not following a link), so two binders never both win. Only `clean` MUST remove a binding; `init --clean` keeps it. `profile use --global <name>` writes only `default-profile`, which `state.local.json` outranks.

`init` MUST bind an unbound directory to the active profile (`{"profile": "lab"}`) when it runs: after picocli has parsed its arguments, and before the profile-setup step, so `EASY_DB_LAB_PROFILE=<name> easy-db-lab init` binds and runs in one command, and an `init` whose arguments do not parse binds nothing. A VPC restore MUST bind the directory to the active profile before it saves `state.json`. Both write `state.local.json` before `state.json`; a failed `init` or restore MUST keep the binding, so a retry with the same profile runs and one with another profile is refused. `state.local.json` MUST NOT be backed up, and `clean` MUST remove it. `clean` in a directory with no `state.json` MUST delete only the files easy-db-lab writes there without a cluster (`state.local.json`, the state lock, the proxy state and env files and their locks, and the tool wrappers); it MUST NOT delete `env.sh`, `kubeconfig`, `sshConfig` or a directory such as `k8s/`, which easy-db-lab cannot tell are its own. `init` in such a directory MUST refuse those files, saying to move them or use a new directory. A file with an unknown key, a name that is not a valid profile name, or any other read failure MUST read as unreadable, naming the file and the reason. The reason MUST NOT hold the file's text, except a key or a name quoted with its control characters, format characters (such as bidi overrides) and line separators replaced and cut to 64 characters.

The active profile MUST be resolved once, at start, before any command runs, from the first of these that names one: the `EASY_DB_LAB_PROFILE` environment variable (an empty value is unset), the workspace's `state.local.json`, the user directory's `default-profile` (written by `profile use --global`), and the built-in `default`. A file source that cannot be read MUST be skipped in that order. A bad `EASY_DB_LAB_PROFILE` value MUST refuse the start in one line naming the source and the value; it MUST NOT fall through. Outside the REPL, `profile setup --name <name>` replaces the active profile after picocli parses the command, for that command only: the CLI runs once more with `<name>` active. Nothing MAY read the arguments before the parse. The REPL keeps the profile resolved when it starts.

The `EASY_DB_LAB_RESTORE_VPC` restore MUST run before a top-level command that is not target-less, and MUST NOT run before a target-less one.

Every command except the target-less ones (`clean`, `version`, `help`, `profile show`, `profile setup`, `profile use`, `socks stop`, `kit list`) MUST fail before it runs, naming both sides and the source of the active profile, when the workspace's `state.local.json` names another profile than the active one, or when its target is at a location other than the active profile's destination's. The check MUST read every file at the time of the check, never at the start of the process, so a file that `init`, `clean`, a VPC restore or `profile use` wrote earlier in the same process (or REPL) is seen. A `default-profile` that cannot be read, when no earlier source named the profile, MUST fail first, before a profile setup could start for the built-in profile, naming the file and `profile use --global <name>`. A workspace with a `state.json` and a missing `state.local.json`, or one that cannot be read, MUST fail, naming the file and the only remedy: restore the file in the form `{"profile": "<name>"}` with the profile this workspace was set up with. The remedy MUST NOT offer deleting the file, and MUST NOT offer `clean`, which would leave a live cluster with no state. A remedy that says how to choose another profile MUST follow the active profile's source: a new workspace when `state.local.json` decides, setting or unsetting `EASY_DB_LAB_PROFILE` when it decides, and otherwise `profile use <name>`, which binds the directory, or `EASY_DB_LAB_PROFILE`. In a directory with no `state.json`, a refusal of its binding MUST also say that `clean` unbinds it. A refusal of a missing or unreadable `state.local.json` MUST list the saved profile names. When a command needs the active profile and it is not set up, the CLI MUST say which profile, where its name came from and which profiles are saved before setup starts; a profile setup that fails MUST fail the command with its exit code, and MUST NOT say to run the command again. The location MUST be compared only once the active profile is set up, so a command that never reads the profile runs before setup; the profile name is always compared. The profile name comparison and the refusal of a `state.local.json` that is missing or cannot be read MUST run before a profile setup could start, so setup never starts for a profile the workspace refuses (for example an `EASY_DB_LAB_PROFILE` that names a profile that is not set up, in a workspace of another profile). When the profile is set up but its file cannot be read, the command MUST fail at the check, naming the profile file, the reason and the remedy; it MUST NOT skip the location comparison. A workspace whose recorded location has a blank region MUST fail at the check, whether or not the profile is set up. A target-less command MUST NOT read the target, so `clean` removes a workspace whose target type this build does not register.

A `state.json` written before the target was recorded (no `target` key) MUST load with its target at the AWS region the file records: `initConfig.region`, or `infrastructure.region` when the file has no `initConfig`. With neither, the load MUST fail naming the file; it MUST NOT fall back to the profile's region. The load MUST NOT write the file; the next save records the target.

#### Scenario: init records the target

- **GIVEN** the active profile `lab`, whose destination is AWS in `eu-west-1`
- **WHEN** the user runs `init`
- **THEN** `state.json` records `target.location` `{"type": "aws", "region": "eu-west-1"}` and no profile
- **AND** `state.local.json` names `lab`

#### Scenario: A command with another active profile fails

- **GIVEN** a workspace whose `state.local.json` names `lab`
- **WHEN** the user runs `status` with `EASY_DB_LAB_PROFILE=default`
- **THEN** it fails naming `lab`, `default` and `EASY_DB_LAB_PROFILE`, and does nothing else

#### Scenario: A workspace whose state.local.json is missing fails

- **GIVEN** a workspace with a `state.json` set up with the profile `lab`, and no `state.local.json`
- **WHEN** the user runs `status`, with any active profile
- **THEN** it fails before any profile setup, naming the file and saying to restore it as `{"profile": "<name>"}` with the profile the workspace was set up with
- **AND** it never offers to delete the file or to run `clean`

#### Scenario: The workspace picks its profile

- **GIVEN** a workspace whose `state.local.json` names `lab`, a `default-profile` that names `ops`, and no `EASY_DB_LAB_PROFILE`
- **WHEN** the user runs a command in the workspace
- **THEN** the active profile is `lab`, from `state.local.json`

#### Scenario: init binds when it runs

- **GIVEN** a directory with no `state.local.json` and no `state.json`
- **WHEN** the user runs `EASY_DB_LAB_PROFILE=lab easy-db-lab init`
- **THEN** `state.local.json` names `lab` and `init` saves `state.json`, in one command

#### Scenario: init with a bad argument binds nothing

- **GIVEN** a directory with no `state.local.json`
- **WHEN** the user runs `init --nosuch`
- **THEN** the command fails on the unknown option
- **AND** the directory has no `state.local.json`

#### Scenario: a failed init keeps the binding

- **GIVEN** a directory with no `state.local.json`, and an active profile `lab`
- **WHEN** `init` fails after it binds, in validation or saving `state.json`
- **THEN** `state.local.json` still names `lab`

#### Scenario: clean with no state.json deletes only easy-db-lab's files

- **GIVEN** a directory with no `state.json` that holds `state.local.json`, `env.sh`, `kubeconfig` and a `k8s/` directory
- **WHEN** the user runs `clean`
- **THEN** `state.local.json` is gone
- **AND** `env.sh`, `kubeconfig` and `k8s/` are unchanged
- **AND** `init` in the directory refuses them, saying to move them or use a new directory

#### Scenario: An unreadable default-profile falls through

- **GIVEN** a `default-profile` that cannot be read, and no other source
- **WHEN** the user runs `profile show`
- **THEN** the active profile is the built-in `default`, and the report names the file problem
- **AND** a command that is not target-less fails naming the file and `profile use --global <name>`

#### Scenario: clean removes a workspace with an unknown target type

- **GIVEN** a `state.json` whose `target.location` has a `type` this build does not register
- **WHEN** the user runs `clean`
- **THEN** `state.json` is removed
- **AND** any other command fails naming the type

#### Scenario: A state from an earlier release loads

- **GIVEN** a `state.json` with no `target` and `initConfig.region` `ap-south-1`
- **WHEN** any command loads it
- **THEN** its target is AWS in `ap-south-1`, and the file is unchanged until the next save

### Requirement: Infrastructure Provisioning

The system MUST provision EC2 instances in AWS with configurable instance types and counts. The system MUST create a per-cluster data bucket for high-volume storage and CloudWatch metrics.

Every AWS resource the system creates MUST carry both marker tags, `easy_cass_lab=1` (the legacy key) and `easy_db_lab=1` (the new key): VPCs and their subnets, security groups, internet gateways and route tables, instances and their volumes, the account and data buckets, key pairs, EMR clusters and OpenSearch domains.  A VPC the user supplies with `init --vpc` is not one the system created, so it gets no marker tag; the subnets, gateway, route tables and security group `up` creates inside it do.  A long-lived resource the system reuses, which may predate the new key (the account bucket, the profile's key pair, and the packer VPC with the resources in it), MUST gain any marker tag it lacks the next time `up` or an image build uses it, keeping its other tags.  Every read of the marker (the IAM conditions, YACE discovery, the `down --all` VPC search, the VPC ownership check, `aws vpcs` and the data-bucket search) MUST stay on the legacy key, because infrastructure created before the new key carries only the legacy one.  Moving the reads to the new key and removing the legacy one is a later change.  The tag keys MUST be named only in `Constants.Vpc`.

#### Scenario: up writes both marker tags

- **GIVEN** an initialized cluster configuration
- **WHEN** `up` creates the cluster
- **THEN** its VPC, instances, volumes and data bucket carry both `easy_cass_lab=1` and `easy_db_lab=1`, and the VPC, instances and volumes also carry the cluster's `ClusterId`

#### Scenario: A reused resource gains the new marker tag

- **GIVEN** an account bucket, a key pair or a packer VPC that carries `easy_cass_lab=1` and not `easy_db_lab=1`
- **WHEN** `up` or an image build reuses it
- **THEN** it carries `easy_db_lab=1` as well, and every tag it carried before is unchanged

#### Scenario: Provision EC2 instances

- **GIVEN** an initialized cluster configuration
- **WHEN** the user provisions the cluster
- **THEN** EC2 instances are launched and accessible via SSH.

#### Scenario: AWS has no capacity for an instance type in a zone

- **GIVEN** a launch during `up` that AWS refuses with `InsufficientInstanceCapacity`
- **WHEN** `up` reports the provisioning failures
- **THEN** it emits `Provision.InstanceCapacityShortage`, which names the node role, the instance type and the availability zone, in place of the generic `Provision.InfrastructureFailure`
- **AND** its text says the failure is a capacity shortage, and suggests a different availability zone (`--azs`) or instance type
- **AND** `up` makes no capacity preflight and no automatic retry in another zone or type.

#### Scenario: K3s deployed on provisioned instances

- **GIVEN** provisioned instances
- **WHEN** provisioning completes
- **THEN** K3s Kubernetes is deployed on all nodes.

#### Scenario: Pod logs and kubelet eviction on a node with a data disk

- **GIVEN** a node whose data disk is mounted at `/mnt/db1`
- **WHEN** its K3s start script runs
- **THEN** `/var/log/pods` is a link to `/mnt/db1/container-logs`, and logs already in `/var/log/pods` are kept
- **AND** the kubelet's hard eviction thresholds for `nodefs.available` and `imagefs.available` are `0%`, so a database that fills its own disk does not make the kubelet evict pods, while the memory and inode thresholds keep their defaults.

#### Scenario: Per-cluster data bucket created

- **GIVEN** cluster provisioning
- **WHEN** infrastructure is created
- **THEN** a per-cluster S3 data bucket named `easy-db-lab-data-<cluster-id>` is created and tagged with cluster metadata.

#### Scenario: CloudWatch metrics on data bucket

- **GIVEN** a per-cluster data bucket
- **WHEN** provisioning completes
- **THEN** CloudWatch S3 request metrics are configured on the data bucket.

### Requirement: Cluster Teardown

The system MUST clean up all AWS resources on cluster teardown. Teardown MUST NOT set any S3 lifecycle, expiry, or retention rule, on the account bucket or on any data bucket, and MUST NOT delete any object that holds the owner's data. `down` MUST NOT accept a `--retention-days` option.

Before any infrastructure is torn down, the system MUST save everything the cluster still holds that is not yet in S3.  It MUST NOT take any VictoriaMetrics or VictoriaLogs snapshot.  The save runs in two phases.

**Phase A, in order:**
1. Mirror every Grafana annotation inside Loki's accepted window (not older than `Constants.Loki.MAX_ENTRY_AGE_HOURS`, not more than `Constants.Loki.MAX_ENTRY_AHEAD_HOURS` ahead) to Loki, reporting any annotation outside it with the `AnnotationsOutsideLokiWindow` warning and keeping it in Grafana and the S3 JSON backup.  This runs only while the logs signal is not yet recorded.
2. Stop the telemetry senders: delete the OTel collector DaemonSet and wait until its pods are gone, so its last batches reach Loki, Mimir and Tempo while they still accept writes.  The stop MUST succeed when the collector is already gone.

**Phase B, in parallel.**  Every step MUST run to completion, and a failed step MUST NOT stop the others:
- **Logs:** the Loki flush.  It MUST stop Loki's ingester with a synchronous flush and wait for the flush to finish, then stop the Loki process and wait until it has exited, so it builds and uploads its index.  IF the mirror failed, the Loki flush MUST NOT run, Loki MUST keep running, and the logs signal fails with the cause "not run, the annotation mirror failed".
- **Metrics:** the Mimir flush.  It MUST stop Mimir's ingester with a synchronous flush and wait for the flush to finish, then stop the Mimir process.
- **Traces:** the Tempo drain.  It MUST wait until Tempo holds no live traces for any tenant and its count of created traces has not changed across two readings at least 2 seconds apart.  Then it MUST poll the control node's disk until no Tempo write-ahead block holds a `meta.json` and every local complete block that holds a `meta.json` also holds its `flushed` marker.  Tempo MUST NOT be stopped or restarted.
- **Profiles:** no flush.  `down` MUST report that profiles need no flush, because Pyroscope writes each batch to S3 before it accepts it.
- **Annotations:** back up the Grafana annotations.

Rules for both phases:
- Every step MUST have a timeout.  The Tempo drain's timeout is 5 minutes.
- `down` MUST only flush, wait for the flush to finish, and refuse to tear down if it did not finish.  It MUST NOT run any other check: no check that a backend runs before its flush, and no check of write-ahead data, head compaction, or objects in S3 after it.
- The logs signal and the metrics signal MUST each be recorded in the cluster state at the moment its flush succeeds, with the time it completed.  One writer MUST make every state write, and each write MUST replace the state file atomically.  A `down` MUST skip a recorded signal.  The annotations backup, the collector stop, the Tempo drain and the profiles report MUST run on every `down` until a save succeeds for every signal.  When every Phase B step succeeds, the record MUST also note that the save is complete, before the infrastructure teardown starts; a later `down` that finds this note MUST skip both phases, open no tunnel, report every signal as already saved, and go straight to the teardown.  `up` MUST clear the record.
- IF any step fails or times out, `down` MUST stop after every Phase B step has finished: it MUST NOT tear down any infrastructure, MUST NOT start, scale up or restart any backend or the collector, and MUST leave each backend as its step left it.  It MUST report every failed signal with its step and cause, the state of each backend (running, ingester stopped, or scaled to 0), and that `down --force` tears down without the data not yet saved, and it MUST exit non-zero.  The write-ahead data and local blocks stay on the control node's disk.
- `down` MUST NOT retry a step within one run.
- `down` MUST NEVER scale Loki or Mimir up or recreate a backend pod.  A teardown that fails after a successful save MUST restore nothing and MUST report the teardown failure.
- The `--force` flag MUST skip both phases.  It MUST list the signals that will not be saved with the teardown preview, before the confirmation prompt.  The list is every signal not yet recorded among logs and metrics, plus traces and annotations, and it is empty once a complete save is recorded; profiles are never listed.
- A cluster that redirects its telemetry MUST skip both phases.
- `up` MUST record in the cluster state that the observability deploy started, just before it starts the deploy and not after it completes, and MUST NOT clear it.  IF the SOCKS tunnel to the control node fails before the save, `down` MUST skip both phases, report `BackupSkipped` with the cause logged, and go on to the teardown only when that record is unset.  When the record is set, `down` MUST abort as for a failed step, whether or not `sshConfig` exists.
- Teardown is final.  Once `down` has saved the tail and started the infrastructure teardown, the cluster is done: no operation is supported on it afterwards (no `up`, no `grafana update-config`, no start, scale-up or restart of any backend).  Re-running `down` is the only supported step.  Behavior of any other operation on such a cluster is out of scope.

#### Scenario: Teardown removes AWS resources

- **GIVEN** a running cluster
- **WHEN** the user tears it down with confirmation
- **THEN** all AWS resources (EC2, NAT gateways, security groups, route tables, subnets, internet gateways, VPC) are terminated.

#### Scenario: Teardown keeps a VPC supplied with --vpc

- **GIVEN** a cluster initialized with `init --vpc <id>`, in a VPC that also holds the user's own resources and other clusters' resources
- **WHEN** `down` runs
- **THEN** only the resources that carry this cluster's `ClusterId` tag are removed: its instances, subnets, security group and internet gateway, and the default route to that gateway in the VPC's route tables
- **AND** the VPC and every untagged or differently tagged resource in it are left as they are
- **AND** the dry-run preview names the VPC as kept

#### Scenario: Teardown by VPC id with no state keeps a VPC easy-db-lab did not tag

- **GIVEN** no cluster state, and a VPC with no easy-db-lab tags (no `easy_cass_lab=1` marker, or no `ClusterId`)
- **WHEN** `down <vpc-id>` runs
- **THEN** only the resources that carry an easy-db-lab `ClusterId` tag and the marker tag are removed
- **AND** the VPC is kept, and `down` says it was kept

#### Scenario: Teardown by VPC id with no state deletes a VPC easy-db-lab created

- **GIVEN** no cluster state, and a VPC that carries the `easy_cass_lab=1` marker and a `ClusterId` tag (or the packer VPC, which carries the marker and its name)
- **WHEN** `down <vpc-id>` runs
- **THEN** the VPC and everything in it are removed

#### Scenario: Teardown sets no expiry rule

- **GIVEN** a running cluster with a data bucket
- **WHEN** `down` completes
- **THEN** no lifecycle or expiry rule exists on `clusters/<name>-<id>/`, on `mimir/`, `loki/`, `tempo/`, `pyroscope/` or `grafana/`, or on the data bucket
- **AND** every object in both buckets is still present

#### Scenario: The retention option no longer exists

- **WHEN** a user runs `down --retention-days 1`
- **THEN** the CLI reports an unknown option and tears nothing down

#### Scenario: Teardown of all clusters

- **GIVEN** multiple clusters
- **WHEN** the user tears down all clusters
- **THEN** every tagged cluster VPC and its resources are removed
- **AND** each per-cluster data bucket that is empty is deleted, and each data bucket that still holds objects is kept with no expiry rule

#### Scenario: Teardown of all clusters finds a VPC with only the legacy marker

- **GIVEN** a VPC that carries `easy_cass_lab=1` and not `easy_db_lab=1`, as every VPC created before the new marker does
- **WHEN** the user runs `down --all`
- **THEN** the VPC is found and torn down like any other easy-db-lab VPC

#### Scenario: Teardown requires confirmation

- **GIVEN** a teardown request without confirmation
- **WHEN** the command runs
- **THEN** the user is prompted for approval before proceeding.

#### Scenario: Declining the confirmation stops nothing

- **GIVEN** a running cluster
- **WHEN** the user declines the teardown prompt, or runs `down --dry-run`
- **THEN** no save step runs, the collector, Loki and Mimir keep running, and nothing is torn down

#### Scenario: A dry run changes nothing

- **GIVEN** a cluster in any teardown mode: the current cluster, a specific VPC, `--all`, or `--packer`, including one where no resources are found
- **WHEN** the user runs `down --dry-run`
- **THEN** the resources that would be deleted are previewed and the command exits zero
- **AND** the cluster state is not changed: it is not marked down, and its VPC and Tailscale device are kept
- **AND** the SOCKS tunnel is not stopped and no Tailscale device is removed

#### Scenario: A dry run after the VPC is gone only previews the device removal

- **GIVEN** a cluster whose VPC an earlier `down` removed, but whose control node is still recorded as a Tailscale device
- **WHEN** the user runs `down --dry-run`
- **THEN** it reports that the device would be removed from the tailnet and exits zero
- **AND** the device stays recorded, the cluster state is not marked down, and the SOCKS tunnel is not stopped

#### Scenario: A dry run with nothing recorded to tear down fails and changes nothing

- **GIVEN** a workspace with no cluster state, or a cluster state that records neither a VPC nor a Tailscale device
- **WHEN** the user runs `down --dry-run`
- **THEN** it reports that there is nothing to tear down and exits non-zero, as `down` without `--dry-run` does
- **AND** the SOCKS tunnel is not stopped and the cluster state is not changed

#### Scenario: The tail of every signal reaches S3 before teardown

- **GIVEN** a running cluster whose Mimir, Loki and Tempo hold data not yet in S3
- **WHEN** the user tears it down
- **THEN** the annotations are mirrored to Loki and the collector is stopped before any flush starts
- **AND** Loki's chunks and index, Mimir's blocks, and every span Tempo received are in S3, and the annotations backup is written, before any infrastructure is torn down
- **AND** no VictoriaMetrics or VictoriaLogs snapshot is taken

#### Scenario: The Phase B steps run in parallel

- **GIVEN** a teardown whose Loki flush, Mimir flush and Tempo drain each take time
- **WHEN** the command runs
- **THEN** the steps run at the same time, and the save takes about as long as its slowest step

#### Scenario: One failed signal does not stop the others

- **GIVEN** a teardown whose Tempo drain times out
- **WHEN** the command runs without `--force`
- **THEN** the Loki flush, the Mimir flush and the annotations backup still finish, and the logs and metrics signals are recorded
- **AND** `down` reports traces as the failed signal with its step and cause, tears nothing down, scales nothing up, names `down --force`, and exits non-zero

#### Scenario: Every failed signal is reported

- **GIVEN** a teardown in which two Phase B steps fail
- **WHEN** the command runs without `--force`
- **THEN** the report names both failed signals, each with its step and cause

#### Scenario: A failed mirror fails only the logs signal

- **GIVEN** a teardown whose annotation mirror fails
- **WHEN** the command runs without `--force`
- **THEN** the Loki flush does not run and Loki keeps running
- **AND** the Mimir flush, the Tempo drain and the annotations backup still run
- **AND** `down` reports the logs signal as failed because the mirror failed, and tears nothing down

#### Scenario: The Tempo drain waits for traces still in memory

- **GIVEN** Tempo holds traces in memory that are not yet in a block
- **WHEN** the Tempo drain runs
- **THEN** it passes only after those traces are in a block that Tempo has uploaded to S3

#### Scenario: Profiles need no flush

- **WHEN** `down` saves the tail
- **THEN** it reports that profiles need no flush because Pyroscope writes each batch to S3 before it accepts it
- **AND** Pyroscope is not stopped

#### Scenario: A failed teardown after a successful save restores nothing

- **GIVEN** a save that succeeded and left Loki and Mimir at 0
- **WHEN** the infrastructure teardown then fails
- **THEN** the teardown failure is reported and `down` exits non-zero
- **AND** neither Loki nor Mimir is scaled up or restarted

#### Scenario: A re-run skips the recorded signals

- **GIVEN** a cluster whose state records the logs and metrics signals, and whose Tempo drain failed
- **WHEN** the user runs `down` again and confirms
- **THEN** the mirror and the Loki and Mimir flushes are skipped and reported as already saved
- **AND** the collector stop, the Tempo drain, the profiles report and the annotations backup run again

#### Scenario: A signal is recorded when its flush finishes

- **GIVEN** a teardown whose Loki and Mimir flushes succeed while the Tempo drain still runs
- **WHEN** the process is interrupted before the Tempo drain ends
- **THEN** the cluster state already records the logs and metrics signals
- **AND** the next `down` skips them

#### Scenario: A re-run after a complete save goes straight to teardown

- **GIVEN** a cluster whose state records a complete save, and whose infrastructure teardown then failed part-way, with the control node already gone
- **WHEN** the user runs `down` again and confirms
- **THEN** no save step runs and no tunnel to the control node is opened
- **AND** every signal is reported as already saved, and the teardown goes ahead

#### Scenario: down runs no verify check

- **GIVEN** a running cluster
- **WHEN** the user tears it down
- **THEN** `down` flushes Loki and Mimir, drains Tempo, and waits for each to finish
- **AND** it runs no Loki, Mimir or Tempo running check, no Loki index write-ahead check, no Loki index-in-S3 check, no Mimir head-compaction check, and no Mimir block-in-S3 check

#### Scenario: A flush that does not finish stops down

- **GIVEN** a teardown whose Mimir ingester shutdown fails or times out
- **WHEN** the command runs without `--force`
- **THEN** the metrics signal fails with its step and cause
- **AND** no infrastructure is torn down, nothing is scaled up, and the report points at `down --force`

#### Scenario: A tunnel failure before the observability stack was ever deployed does not block teardown

- **GIVEN** an `up` that stopped before it started the observability deploy, so the record is unset
- **WHEN** `down` cannot establish the SOCKS tunnel
- **THEN** `down` reports that the save was skipped and tears the infrastructure down

#### Scenario: A tunnel failure after the observability deploy started stops down

- **GIVEN** the record is set, with or without an `sshConfig` in the workspace
- **WHEN** `down` cannot establish the SOCKS tunnel
- **THEN** `down` tears nothing down, reports the tunnel step as the failure and exits non-zero

#### Scenario: The collector stop succeeds when the collector is gone

- **GIVEN** a cluster whose collector DaemonSet was already deleted by an earlier `down`
- **WHEN** `down` runs again
- **THEN** the collector stop succeeds and the save continues

#### Scenario: --force lists what it will not save before the prompt

- **GIVEN** a cluster whose state records the logs signal only
- **WHEN** the user runs `down --force`
- **THEN** the preview lists metrics, traces and annotations as not saved, before the confirmation prompt
- **AND** profiles are not listed
- **AND** after confirmation, both phases are skipped and teardown proceeds

#### Scenario: Teardown is final

- **GIVEN** a cluster on which `down` has completed a successful save and started the infrastructure teardown
- **WHEN** the operator continues
- **THEN** re-running `down` is the only supported operation on that cluster
- **AND** no `up`, `grafana update-config`, or backend start, scale-up or restart is supported on it

#### Scenario: down does nothing about the compactor

- **GIVEN** a cluster whose control node runs the account compactor, as the holder or as a standby
- **WHEN** `down` runs
- **THEN** it flushes every backend, waits for each flush, and refuses to tear down if a flush did not finish
- **AND** it does not count other clusters, does not stop or start any compactor, and does not touch any lease

### Requirement: Cluster Status

The system MUST provide comprehensive status of cluster resources including nodes, networking, Kubernetes pods, and running workloads.

#### Scenario: Display cluster status

- **GIVEN** a running cluster
- **WHEN** the user checks status
- **THEN** the state of EC2 instances, VPC networking, K8s pods, stress jobs, and database versions is displayed.

### Requirement: Local Cleanup

The system MUST allow cleanup of locally generated cluster files.

Cleanup MUST remove only what easy-db-lab wrote in `bin/`: the ten tool wrappers, the `edl-socks-tunnel` script, and the marker, by name. It MUST NOT remove any other file in `bin/`, and MUST remove `bin/` itself only when it is then empty.

#### Scenario: Remove local cluster files

- **GIVEN** a previously initialized cluster
- **WHEN** the user runs local cleanup
- **THEN** state files, SSH config, the proxy env file, and cached configuration are removed.

#### Scenario: Cleanup removes the wrappers

- **GIVEN** a workspace whose `bin/` holds only the tool wrappers, `edl-socks-tunnel`, and their marker
- **WHEN** the user runs local cleanup
- **THEN** the wrappers, `edl-socks-tunnel`, the marker, and the `bin/` directory are removed

#### Scenario: Cleanup keeps files it did not write

- **GIVEN** a workspace whose `bin/` holds the tool wrappers, the marker, and another file
- **WHEN** the user runs local cleanup
- **THEN** the wrappers and the marker are removed
- **AND** the other file and `bin/` remain

### Requirement: Concurrent commands keep each other's cluster state changes

Several commands MAY run in one workspace at once, for example `spark init` while `opensearch start` runs. A command MUST NOT write back a whole copy of the cluster state that it loaded earlier. Each change MUST be applied under an exclusive lock on `state.json.lock`, next to `state.json`: the command reads `state.json` again, applies only its own change to what it read, writes a temp file and renames it over `state.json`. A command MUST hold the lock only for that read, change and rename, never while it waits on a cloud provider or a node. Only `init`, and a restore that found no `state.json`, write a whole new state.

A command that cannot take the lock within 30 seconds, or cannot parse `state.json`, MUST fail with a message that names the file, and MUST write nothing. A change to a workspace with no `state.json` MUST fail and tell the user to run `init`.

#### Scenario: A long command keeps a change saved while it worked

- **GIVEN** `spark init` loaded the cluster state and is waiting for its cluster
- **WHEN** `opensearch start` saves its domain, and then `spark init` saves its cluster
- **THEN** `state.json` holds both the OpenSearch domain and the Spark cluster

#### Scenario: Concurrent writers lose nothing

- **GIVEN** several processes, each with its own stale copy of the cluster state
- **WHEN** they each save their own changes at the same time
- **THEN** `state.json` holds every change each of them saved
- **AND** no temp file is left beside it

#### Scenario: A lock that is never released fails the change

- **GIVEN** another process holds `state.json.lock`
- **WHEN** a command tries to change the cluster state for longer than the timeout
- **THEN** the command fails with a message that names the lock file
- **AND** `state.json` is unchanged

#### Scenario: Cleanup removes the lock file

- **GIVEN** a workspace whose state was changed at least once
- **WHEN** the user runs local cleanup
- **THEN** `state.json.lock` is removed with `state.json`

### Requirement: Cluster State Backup

The system MUST back up cluster configuration files to S3 for recovery.

#### Scenario: Incremental config backup

- **GIVEN** a running cluster
- **WHEN** configuration changes occur
- **THEN** changed files are incrementally backed up to S3.

#### Scenario: Full config backup

- **GIVEN** a cluster with backed-up state
- **WHEN** the user triggers a full backup
- **THEN** all configuration files (state, SSH config, kubeconfig, cassandra patches) are persisted to S3.

### Requirement: Cluster State Restore

The system MUST support restoring cluster configuration from S3 using VPC identification. A restored workspace MUST get its tool wrappers and its proxy env file, so wrapped tools and `env.sh` work without running `up`. A restored workspace MUST also get an `sshConfig` and `env.sh` generated for the machine that restores, from the restored state and that machine's SSH key and SSH transport, so `status` and the SOCKS tunnel work without running `up`. `sshConfig` is never backed up: it holds the key path and routing of the machine that wrote it. A profile name is local to a machine and the backup holds none (`state.local.json` is never backed up), so the restore MUST bind the directory to the active profile before it saves `state.json`, and keep the restored target's location and infrastructure. A restore MUST never rebind a directory: into a directory bound to another profile, or one with a `state.json` and a missing or unreadable `state.local.json`, it MUST fail before it reads the VPC or writes anything, naming both profiles or the file; a directory bound to the same profile is left as it was; when its location is not the active profile's, the restore MUST fail naming both locations, and MUST fail before it writes any downloaded file into the workspace, so the workspace is left as it was.

#### Scenario: Restore a cluster from another location

- **GIVEN** a backed-up `state.json` whose target is at `aws eu-west-1`, and an active profile at `aws us-west-2`
- **WHEN** the user restores it
- **THEN** the restore fails naming both locations
- **AND** it tells the user to restore with a profile whose destination is at `aws eu-west-1`, chosen as the active profile's source allows: a new workspace when `state.local.json` chose the profile (its profile never changes), setting or unsetting `EASY_DB_LAB_PROFILE` when it chose it, and otherwise `profile use <name>`, which binds this directory, or `EASY_DB_LAB_PROFILE`
- **AND** the workspace's files are unchanged

#### Scenario: Restore a cluster created under another profile name

- **GIVEN** a backed-up `state.json` written on another machine under the profile `laptop`, at the active profile's location
- **WHEN** the user restores it into a workspace with no `state.json` and no `state.local.json`, with the active profile `lab`
- **THEN** `state.local.json` names `lab`, the restored target keeps the backup's location and infrastructure
- **AND** the next command in the workspace passes the target check

#### Scenario: A restore never rebinds a workspace

- **GIVEN** a workspace whose `state.local.json` names `old`, with or without a `state.json`
- **WHEN** the user restores a VPC with the active profile `lab`
- **THEN** the restore fails naming `old` and `lab`, and says a workspace's profile never changes, before it looks up the VPC
- **AND** the workspace's files are unchanged

#### Scenario: Restore state from VPC ID

- **GIVEN** a VPC ID from a previously provisioned cluster
- **WHEN** the user restores state
- **THEN** cluster configuration is recovered from S3 and the local environment is rebuilt.
- **AND** the tool wrappers, their marker, and the proxy env file are written
- **AND** `sshConfig` and `env.sh` are written for this machine and name every restored host

#### Scenario: Restore when no backup exists

- **GIVEN** no backup exists for a VPC
- **WHEN** restore is attempted
- **THEN** the user is informed that no configuration was found.

### Requirement: Architecture derived from instance type

The system MUST derive each node group's CPU architecture from that group's resolved instance type at initialization time, and MUST persist the derived architecture per node group in cluster state. The system MUST NOT expose any option to set the architecture directly.

Derivation MUST fail fast at initialization, before any EC2 instance is created, when the architecture cannot be determined. The system MUST NOT fall back to a default architecture.

#### Scenario: Architecture is derived from the instance type

- **GIVEN** a user initializes a cluster and specifies an instance type for a node group but does not — and cannot — specify an architecture
- **WHEN** the cluster is initialized
- **THEN** the architecture for that node group is derived from the instance type
- **AND** the derived architecture is persisted per node group in cluster state.

#### Scenario: Each node group may resolve to a different architecture

- **GIVEN** a user specifies a database instance type of one architecture and an application instance type of another
- **WHEN** the cluster is initialized
- **THEN** each node group's architecture is derived independently from its own instance type.

#### Scenario: Initialization fails fast when the architecture cannot be derived

- **GIVEN** a user specifies an instance type whose architecture cannot be determined (the instance type is unknown in the region, or it maps to no single supported architecture)
- **WHEN** the cluster is initialized
- **THEN** initialization fails with an error naming the instance type
- **AND** no EC2 instances are created
- **AND** the system does not fall back to a default architecture.

### Requirement: Provisioning reports success only when it fully succeeded

The system MUST NOT report successful provisioning unless every provisioning step succeeded and every node is Ready.

A shared provisioning step is one that runs once for the cluster: writing configuration files, the control node's steps, the K3s server, the CNI install, Tailscale startup, StorageClass creation, IAM policy application, observability deployment and nested commands.  When a shared step fails, `up` MUST abort at that step and exit non-zero.

A node step is one that runs for one database or application node: running, status checks, SSH, setup, the image check, registry TLS, join, registration and Ready.  A failed node step MUST be retried and then fixed by replacing the node, as "up replaces a node whose step keeps failing" says.  It MUST NOT abort the other nodes.  A node that cannot be brought up MUST make `up` exit non-zero once the other nodes have finished.

There is no provisioning step whose failure may be logged and stepped over.  A step that is skipped because there is nothing for it to do has not failed.  A step that was attempted and threw has failed: a shared step aborts provisioning, and a node step is retried, replaced, or fails its node.

This applies to every step invoked during provisioning, including nested commands whose exit codes were previously discarded, and to operations whose results were previously reduced to a log line.

#### Scenario: A failing shared provisioning step aborts `up`
- **WHEN** a shared provisioning step fails during `up` (writing configuration files, a control node step, K3s server start, the CNI install, StorageClass creation, Tailscale startup, IAM policy application, or observability deployment)
- **THEN** `up` SHALL abort at that step
- **AND** `up` SHALL exit non-zero
- **AND** the reported error SHALL identify the step that failed

#### Scenario: A failing node step does not abort the other nodes
- **GIVEN** an `up` of several db nodes
- **WHEN** a step of db3 fails
- **THEN** db3's step SHALL be retried, and then db3 replaced, as its limits allow
- **AND** the other nodes SHALL continue through their own steps without waiting for db3

#### Scenario: A node that cannot be brought up fails `up` after the others finish
- **GIVEN** a node that fails for good: it ran out of replacements, it failed a step that a replacement cannot fix, or the cluster replacement limit was reached
- **WHEN** every other node's steps have ended
- **THEN** `up` SHALL run the shared steps that follow the nodes for the nodes that came up
- **AND** `up` SHALL exit non-zero
- **AND** the reported error SHALL name each failed node, the step it failed and why

#### Scenario: A failing nested command aborts `up`
- **WHEN** `up` invokes a nested command and that command returns a non-zero exit code
- **THEN** `up` SHALL abort
- **AND** `up` SHALL exit non-zero

#### Scenario: Unreachable cluster API aborts `up`
- **GIVEN** the cluster's Kubernetes API cannot be reached
- **WHEN** `up` attempts to apply node labels, StorageClasses, or the observability stack
- **THEN** `up` SHALL abort and exit non-zero
- **AND** `up` SHALL NOT report a successfully provisioned cluster

#### Scenario: Progress events assert only verified outcomes
- **WHEN** a provisioning step emits an event announcing its completion
- **THEN** that event SHALL be emitted only if the step actually succeeded

#### Scenario: Explicit opt-out is not a failure
- **WHEN** the user passes `--no-setup`
- **THEN** node setup SHALL be skipped
- **AND** `up` SHALL exit zero if all remaining steps succeeded

### Requirement: Cluster shape invariants are validated before provisioning

The system MUST validate the cluster's required shape before any AWS resource is provisioned, so that an unsatisfiable configuration fails before EC2 instances are launched rather than being discovered part-way through `up`.

A cluster MUST have a control node. An S3 bucket MUST be configured. Neither may be treated as an optional condition that causes provisioning steps to be silently skipped.

#### Scenario: Missing control node fails before provisioning
- **GIVEN** a cluster configuration that would produce no control node
- **WHEN** the user runs `up`
- **THEN** the command SHALL fail before any EC2 instance is launched
- **AND** the error SHALL state that a control node is required

#### Scenario: Missing S3 bucket fails before provisioning
- **GIVEN** no S3 bucket is configured
- **WHEN** the user runs `up`
- **THEN** the command SHALL fail before any EC2 instance is launched
- **AND** the error SHALL state that an S3 bucket is required

#### Scenario: Provisioning steps do not defend against missing invariants
- **WHEN** provisioning proceeds past validation
- **THEN** no provisioning step SHALL skip its work on the grounds that a control node or S3 bucket is absent

### Requirement: A cluster with zero database nodes is a valid configuration

The system MUST support provisioning a cluster with no database nodes. Workloads such as Trino with OpenSearch require a control node and application nodes but no database nodes.

Work that exists solely to serve database nodes MUST be skipped without warning when there are none. A supported configuration MUST NOT produce warning output.

#### Scenario: Zero database nodes provisions successfully
- **GIVEN** a cluster configuration with a control node, application nodes, and zero database nodes
- **WHEN** the user runs `up`
- **THEN** provisioning SHALL complete successfully and exit zero

#### Scenario: Database node registration waits only for the nodes that exist
- **GIVEN** a cluster with zero database nodes
- **WHEN** provisioning waits for the K3s nodes to register
- **THEN** it SHALL wait for the control and application nodes only
- **AND** no warning SHALL be emitted to the user

### Requirement: Control node SSH readiness is confirmed before it is used

The system MUST confirm that the control node is accepting SSH connections before any provisioning step depends on connecting to it.

#### Scenario: Provisioning waits for control node SSH
- **WHEN** `up` waits for instances to become reachable
- **THEN** the wait SHALL include the control node, not only database nodes
- **AND** provisioning SHALL NOT proceed to node setup or tunnel establishment until the control node accepts SSH connections

#### Scenario: Control node that never accepts SSH aborts `up`
- **GIVEN** the control node does not accept SSH connections within the retry window
- **WHEN** `up` waits for SSH readiness
- **THEN** `up` SHALL exit non-zero

### Requirement: up checks the account can hold the new instances before it launches any

Before its first RunInstances, `up` MUST check that the account can hold the instances it is about to launch, and MUST fail without launching any instance when it cannot.  Every check counts only the instances to be launched: the ordinals in `0` to the configured count of each server type that no running or pending instance of that type holds, the same ordinals the launch fills.  When nothing is to be launched, `up` MUST make no capacity call and the checks pass.

The checks are:

1. The configured availability zones number at most `Constants.Vpc.MAX_AVAILABILITY_ZONES`.
2. Each instance type is offered in every zone its new instances land in (ordinal `i` lands in zone `i % zones`).
3. The On-Demand standard vCPU quota (`L-1216C47A`) minus the vCPUs of the running and pending On-Demand standard-family instances covers the new instances' vCPUs.  An instance type outside the standard families (A, C, D, H, I, M, R, T, Z) is not counted against it; `up` reports that its family's quota is not checked.
4. The network interface quota (`L-DF5E4CA3`) minus the network interfaces in the region covers the new nodes' interfaces: one per node under Flannel; under Cilium, the interfaces its node address and `Constants.Capacity.POD_ADDRESSES_PER_NODE` pod addresses fill, at most the type's maximum.
5. Each zone's subnet has free addresses for the node address of each new node landing in it, and under Cilium its pod addresses.  Without a VPC yet, the subnet size comes from the VPC CIDR.
6. Once the subnets and the security group exist, a RunInstances dry run of each server type's first RunInstances call, the same request that call makes (its subnet, count and ordinal tags, and the real AMI, instance type, security group, instance profile and key), answers `DryRunOperation`.  A throttled (`RequestLimitExceeded`) or 5xx answer is retried; only the final answer decides.

Every shortfall MUST be reported with a typed event naming what is short and by how much, and all of them MUST be reported before `up` stops.

#### Scenario: A cluster the account can hold passes

- **GIVEN** an account with room for the new instances
- **WHEN** the user runs `up`
- **THEN** every check passes and the instances are launched

#### Scenario: Too few vCPUs fails before any launch

- **GIVEN** an On-Demand standard vCPU quota that leaves fewer vCPUs free than the new instances need
- **WHEN** the user runs `up`
- **THEN** `up` fails before any RunInstances, naming the vCPUs needed, the vCPUs available and the shortfall

#### Scenario: A re-run with a larger count checks only the added instances

- **GIVEN** a cluster of 1,000 db nodes that already run, and a configured count of 1,002
- **WHEN** the user runs `up` again
- **THEN** the checks count 2 new db nodes, and only those are dry-run and launched

#### Scenario: Nothing to launch makes no capacity call

- **GIVEN** a cluster whose every configured instance already runs
- **WHEN** the user runs `up` again
- **THEN** no quota, offering, network interface, subnet or dry-run call is made

#### Scenario: A subnet short of addresses names its zone

- **GIVEN** a zone whose subnet has fewer free addresses than its new nodes and their pods need
- **WHEN** the user runs `up`
- **THEN** `up` fails before any launch, naming the zone, the addresses needed, the addresses free and the shortfall

#### Scenario: A launch AWS would refuse fails with AWS's message

- **GIVEN** a launch AWS refuses, for example for a missing permission or an unknown AMI
- **WHEN** `up` dry-runs it after the subnets and the security group exist
- **THEN** `up` fails before any real RunInstances, with AWS's error code and message

### Requirement: up works with 1,000 database nodes

`up` MUST provision and set up a cluster of 1,000 database nodes, and a re-run of `up` with a larger count MUST launch only the missing nodes.

- Discovery MUST read every page of DescribeInstances, count running and pending instances, and run once per `up`.
- A discovered instance that is pending, or has no public IP, MUST be waited on as a new instance is, until it runs with a public IP and passes its status checks, and MUST be kept with the IPs that wait read, so no host in the cluster state has a blank address.
- The instances to launch MUST be the ordinals in `0` to the configured count that no existing instance's alias holds, so a re-run fills the gaps an interrupted `up` left and never reuses the alias of a running instance.  Ordinal `i` is named `<serverType><i>` and lands in subnet `i % subnets`.
- RunInstances MUST launch one call per subnet, with `minCount = maxCount = n`, in chunks of at most `Constants.Scale.RUN_INSTANCES_CHUNK`, with a client token, and retry a throttled call (`RequestLimitExceeded`) with the same token.  The ordinals of one call are `subnets` apart, a gap starting a new call, and the call tags its instances with its first ordinal and that stride (`Constants.Scale.FIRST_ORDINAL_TAG`, `Constants.Scale.ORDINAL_STRIDE_TAG`), so the instance with launch index `k` is `first + k * stride`.  Each instance also gets its `Name` tag after launch.
- Each launched instance MUST be recorded in the cluster state as soon as RunInstances returns it, before it is named.
- Discovery MUST name an instance from its `Name` tag, or, when that tag never landed, from its launch ordinal tags and launch index.  The hosts in the cluster state MUST be one per alias, in ordinal order.
- The running wait MUST wait for every instance ID, tolerate `InvalidInstanceID.NotFound` while EC2 catches up, and ask only about the instances not yet running.  An instance it finds shutting-down, terminated, stopping or stopped MUST be seen at the poll that sees it and MUST NOT be waited on until the deadline.  A database or application node in that state MUST be replaced at once, as "up replaces a node whose step keeps failing" says; `up` fails only when it cannot be replaced.  DescribeInstanceStatus and DescribeInstances requests MUST name at most 100 IDs.
- Each node's steps (the SSH readiness wait, instance setup, the Cilium node image check, registry TLS, the K3s agent join) MUST run in that node's own pipeline, as "up brings each node up in its own pipeline" says.  At most `Constants.Scale.HOST_CONCURRENCY` SSH sessions MUST be open at once across all pipelines, and at most `Constants.Scale.JOIN_CONCURRENCY` nodes MUST join at once.  AxonOps MUST run once, after every pipeline has ended, on at most `Constants.Scale.HOST_CONCURRENCY` hosts at once.
- Each node's pipeline MUST wait until its own node is registered and Ready, and the StorageClasses MUST be made only after every pipeline has ended.  The node type and ordinal labels MUST be set in each agent's K3s configuration, not by a later per-node label call.
- The observability readiness wait MUST list pods once per poll under one deadline, and the rollout deadline MUST grow with the node count.  A pod with a container in a terminal state (`CrashLoopBackOff`, `ImagePullBackOff`, `ErrImagePull`, `Error`) MUST end the wait at the poll that sees it, naming the pod, the container and the reason; it MUST NOT be retried until the deadline.
- The observability rollout wait MUST, for each workload still rolling out, inspect that workload's pods of its latest template on every poll.  Those are the pods its selector matches that the workload owns (a pod's `ownerReferences` name the DaemonSet's uid, or the uid of the Deployment's current ReplicaSet), so another workload whose selector overlaps never fails it.  A DaemonSet's pod is of its latest template when its `pod-template-generation` label is the template's generation, or when its `controller-revision-hash` label is the hash of the DaemonSet's highest ControllerRevision, so a pod kept through a template set back to an earlier one (A, then B, then A) counts as current.  It MUST end the wait at the poll that sees a container of such a pod in a terminal state (the same classification as the readiness wait, except that a container in `CrashLoopBackOff` counts only once its `restartCount` reaches 3, `Constants.K8s.ROLLOUT_CRASH_LOOP_MIN_RESTARTS`, and the error then names the restart count and, for any container failure, how the container last exited (`last exit <code> (<reason>)`) and how many other current pods of the workload fail for the same reason), or a pending DaemonSet's pod that is not Ready on a node whose `Ready` condition has been `False` or `Unknown` for longer than 60 seconds (`Constants.K8s.ROLLOUT_NODE_NOT_READY_GRACE_SECONDS`), measured from the condition's `lastTransitionTime` (a pod that is already Ready never fails the wait for its node; a missing or unparseable `lastTransitionTime` counts as just transitioned).  A pending DaemonSet's terminating pod of an older template, on a node with no pod of the current template, MUST have its node judged the same way, because a rolling update creates the new pod there only after the old one is gone; the error then names the DaemonSet, the old pod and the node.  An image pull failure (`ErrImagePull`, `ImagePullBackOff`) or an `Error` still fails the wait at once; a crash loop fails it after 3 restarts.  It MUST read only the nodes of those pods, by name, and not list every node; it reads at most `Constants.K8s.ROLLOUT_NODE_CHECKS_PER_LOOK` of them per workload per poll, each poll reading on, by node name, from the last node the previous poll read and wrapping round, so a node that stays unready is read within `ceil(S / bound)` polls, where S is the number of distinct such nodes over those polls, even while other pods become Ready or are scheduled between polls.  The error MUST start with `Rollout cannot complete:` and name the workload, the pod, the node and the reason, and the wait MUST emit `K8s.RolloutBlocked` with those fields first.  A rollout that is only slow (pods being created, images being pulled) MUST still wait until the deadline.  While it waits, it MUST emit `K8s.RolloutsProgress` (the elapsed time and the workloads still pending) when that set changes, and every `Constants.Scale.PROGRESS_INTERVAL_SECONDS` while it does not.  When the deadline passes, it MUST emit `K8s.RolloutsTimedOut` and fail with an error naming each pending workload, what it waits on, and the pods it waits on (current pods not Ready, and stranded old pods) with each pod's node and state, at most `Constants.K8s.ROLLOUT_UNREADY_PODS_LISTED_PER_WORKLOAD` per workload and a count of the rest.

#### Scenario: Launched instances survive a failure later in up

- **GIVEN** an `up` whose second RunInstances call, running wait, or status check fails
- **WHEN** `up` stops
- **THEN** every instance already launched is in the cluster state, and a re-run does not launch it again

#### Scenario: A re-run fills the gaps a partial launch left

- **GIVEN** a cluster of 9 configured db nodes in 3 subnets whose db0, db3 and db6 run, because the launch into the second subnet failed
- **WHEN** `up` runs again
- **THEN** it launches exactly db1, db2, db4, db5, db7 and db8, each in subnet `ordinal % 3`, and the capacity checks count those six in those zones

#### Scenario: An instance whose name tag failed is still found

- **GIVEN** an `up` whose CreateTags call fails after RunInstances returned the instances
- **WHEN** `up` stops, and a later `up` discovers the cluster
- **THEN** the instances are in the cluster state, and discovery names them from their launch tags and does not launch them again

#### Scenario: A re-run in the pending window waits for the pending instances

- **GIVEN** an `up` that launched db0, which is still pending with no public IP
- **WHEN** `up` runs again
- **THEN** it waits until db0 runs and passes its status checks, does not launch it again, and records db0 with its public IP

#### Scenario: An instance EC2 ends during the running wait is replaced at once

- **GIVEN** an `up` waiting for db1 to run
- **WHEN** EC2 reports db1 terminated
- **THEN** `up` sees it at that poll, well before the wait's deadline, and replaces db1 under the same alias, within the replacement limits

#### Scenario: A crash-looping pod fails the rollout wait after 3 restarts

- **GIVEN** an observability workload still rolling out whose current pod's container is in `CrashLoopBackOff`
- **WHEN** `up` waits for the observability rollouts
- **THEN** the wait goes on while the container has restarted fewer than 3 times
- **AND** fails at the poll that sees it in `CrashLoopBackOff` with 3 or more restarts, naming the workload, the pod, the node, the reason, the restart count and the container's last exit code

#### Scenario: A rollout that times out names the pods it waits on

- **GIVEN** an observability workload whose pod never becomes Ready, and has no container in a terminal state
- **WHEN** `up` waits for the observability rollouts and the deadline passes
- **THEN** the wait fails with an error naming the workload, what it waits on, and its unready pods, each with its node and state

#### Scenario: A DaemonSet pod that cannot pull its image fails the rollout wait at once

- **GIVEN** an observability DaemonSet whose pod on one node is in `ErrImagePull` or `ImagePullBackOff`
- **WHEN** `up` waits for the observability rollouts
- **THEN** the wait fails at the poll that sees it, well before the deadline, with an error naming the DaemonSet, the pod, the node and the reason

#### Scenario: A DaemonSet pod on a NotReady node fails the rollout wait after the node has been NotReady for 60 s

- **GIVEN** a pending observability DaemonSet with a pod that is not Ready on a node whose `Ready` condition is `False` or `Unknown`
- **WHEN** `up` waits for the observability rollouts
- **THEN** the wait fails after the node has been NotReady for 60 s, naming the DaemonSet, the pod, the node and the node's condition
- **AND** a node that has been NotReady for 60 s or less does not fail the wait

#### Scenario: A re-run continues the numbering

- **GIVEN** a cluster whose db0 to db999 run
- **WHEN** `up` runs with a count of 1,002
- **THEN** it launches db1000 and db1001, in subnets `1000 % subnets` and `1001 % subnets`

#### Scenario: Every node registers before the storage classes are made

- **WHEN** `up` brings up every node
- **THEN** the StorageClasses are made only after every node's pipeline has ended, and a node that does not register in time is retried, replaced, or fails `up` by name

### Requirement: Workspace files resolve against the workspace

Every workspace-owned file the CLI opens SHALL resolve against the workspace directory, never against the process's current directory. This covers `state.json`, `kubeconfig`, `environment.sh`, `setup_instance.sh`, `cassandra-jmx-rules.yaml`, `axonops-workbench.json`, the default `authorized_keys/` directory of `upload-keys`, the local Cassandra version conf directories, `profiles/` and `logs/`. The workspace directory SHALL be absolute. A path the user types as an argument (including the `[file]` of `cassandra write-config` and `cassandra update-config`) SHALL resolve against the process's current directory, as before. A workspace file name SHALL be a relative name inside the workspace: a blank or absolute name, and a name that normalizes to the workspace itself or outside it (such as `.`, `..` or `a/../..`), SHALL be refused, and so SHALL a name whose directory, with its links followed, is outside the workspace's real path. A recursive delete of a workspace path SHALL unlink a symbolic link, at the top or anywhere below, and SHALL NOT delete what the link points at; a delete that cannot remove a file SHALL fail the command with a message naming the path. A write to a workspace file whose name is a symbolic link SHALL replace the link with a regular file and leave the link's target unchanged. Together these mean no command (for example `kit uninstall ..`) can delete or write outside the workspace. A kit's `__KUBECONFIG__` SHALL be the workspace kubeconfig's absolute path, and a kit script SHALL use the `KUBECONFIG` the CLI sets for its process rather than a path rendered into it. A command SHALL create no file in the process's current directory unless that directory is the workspace.

#### Scenario: State is read and written in the workspace

- **GIVEN** a workspace W and a process whose current directory is a different directory D
- **WHEN** a command saves and then reloads cluster state
- **THEN** it writes and reads `W/state.json`
- **AND** nothing is created in D

#### Scenario: Kubernetes client uses the workspace kubeconfig

- **GIVEN** a workspace W holding `kubeconfig`, and a process whose current directory is D
- **WHEN** a command builds a Kubernetes client
- **THEN** the client is configured from `W/kubeconfig`

#### Scenario: Other workspace files resolve against the workspace

- **GIVEN** a workspace W and a process whose current directory is D
- **WHEN** `setup-instances` (and the node setup `up` runs), `cassandra download-config`, `cassandra update-config`, `cassandra start`, the profiling fetch, or Spark log download opens or writes its workspace file
- **THEN** each path is under W

#### Scenario: A write through a linked workspace file stays in the workspace

- **GIVEN** a workspace W whose `sshConfig` is a symbolic link to a file outside W
- **WHEN** a command writes `sshConfig` (or `environment.sh`, `axonops-workbench.json`, `kubeconfig`)
- **THEN** `W/sshConfig` is a regular file with the new content
- **AND** the file outside W is unchanged

#### Scenario: Today's normal case is unchanged

- **GIVEN** the process's current directory is the workspace
- **WHEN** any command runs
- **THEN** it reads and writes the same files as today

#### Scenario: Missing state names its absolute path

- **GIVEN** a workspace W with no `state.json`
- **WHEN** a command loads or updates cluster state
- **THEN** the error names the absolute path of `W/state.json` and tells the user to run the command from the cluster's workspace or run `init` there

#### Scenario: A workspace file name outside the workspace is refused

- **GIVEN** a workspace W
- **WHEN** a command resolves the workspace file `.`, `..`, `a/../..` or an absolute path, for example `kit uninstall ..`
- **THEN** it fails naming the workspace and the name, and nothing inside or outside W is deleted

#### Scenario: A workspace file name that leaves the workspace through a link is refused

- **GIVEN** a workspace W holding `out`, a symbolic link to a directory outside W
- **WHEN** a command resolves the workspace file `out/file`
- **THEN** it fails naming the workspace and the name; resolving `out` itself returns the link, which a delete unlinks without touching its target

#### Scenario: A directory the CLI writes into does not lead outside the workspace through a link

- **GIVEN** a workspace W whose `logs` (or `profiles`, `profiles/<host>`, `bin`, the restored `k8s`, or a Cassandra version conf directory) is a symbolic link to a directory outside W
- **WHEN** a command writes into that directory: the SOCKS tunnel log, the profiling fetch or flamegraph, the tool wrappers, a backup restore, or `cassandra download-config`
- **THEN** it fails naming the workspace and the directory, and nothing is written outside W
- **AND** a link to a directory inside W is followed as usual

#### Scenario: A failed cleanup does not hide the failure that caused it

- **GIVEN** a kit install or a `cassandra download-config` that fails and then cannot delete its partial directory
- **WHEN** the command reports the failure
- **THEN** the reported error is the one that stopped the command, and the failed delete is attached to it

#### Scenario: Uploading authorized keys leaves no file behind

- **WHEN** the user runs `upload-keys`
- **THEN** no `authorized_keys_extra` file remains in the workspace or the current directory

#### Scenario: upload-keys with no directory reads the workspace's keys

- **GIVEN** a workspace W holding `authorized_keys/`, and a process whose current directory is D
- **WHEN** the user runs `upload-keys` with no directory
- **THEN** it reads the `.pub` files in `W/authorized_keys`

#### Scenario: A typed path resolves where it was typed

- **GIVEN** a process whose current directory is D
- **WHEN** the user runs `upload-keys keys` with a relative directory
- **THEN** it reads `D/keys`

### Requirement: K3s server runs on embedded etcd on the data disk

The K3s server on the control node SHALL use embedded etcd, with one member, as its datastore, and SHALL NOT use kine or sqlite.  It MUST be one server; this is not high availability.

`start-k3s-server.sh` SHALL write `/etc/rancher/k3s/config.yaml.d/20-datastore.yaml` on every run, before it starts `k3s.service`.  The file SHALL set `cluster-init: true` and the etcd argument `quota-backend-bytes=8589934592` (8 GiB).  The K3s agent SHALL NOT be given any datastore setting.

etcd data SHALL be on the control node's data disk, at `/mnt/db1/k3s/server/db/etcd` (K3s's data dir `/var/lib/rancher/k3s` links to `/mnt/db1/k3s`).  When `/mnt/db1` is not a mount point, `start-k3s-server.sh` MUST fail before it starts K3s, with a message that names `/mnt/db1` and says K3s's datastore needs the data disk, and MUST NOT put K3s's data on the root volume.

K3s's scheduled etcd snapshots SHALL keep K3s's defaults: twice a day, into `/mnt/db1/k3s/server/db/snapshots`, the five newest scheduled snapshots kept.  These snapshots are K3s's internal recovery files, not owner data; no owner data is written to etcd or to the snapshot directory.  Scheduled snapshots MUST NOT be disabled.

#### Scenario: up creates an etcd-backed server

- **GIVEN** a cluster being provisioned with `up`
- **WHEN** the K3s server has started
- **THEN** `kubectl get --raw '/readyz?verbose'` lists `[+]etcd ok`
- **AND** the control node carries the label `node-role.kubernetes.io/etcd=true`
- **AND** `/mnt/db1/k3s/server/db/etcd/member` exists on the control node and `/mnt/db1/k3s/server/db/state.db` does not.

#### Scenario: The datastore settings are written on every run

- **GIVEN** a control node whose data disk is mounted at `/mnt/db1`
- **WHEN** `start-k3s-server.sh` runs, once or again on a re-run of `up`
- **THEN** `/etc/rancher/k3s/config.yaml.d/20-datastore.yaml` holds `cluster-init: true` and the etcd argument `quota-backend-bytes=8589934592`, once each
- **AND** the kubelet eviction drop-in `10-kubelet-eviction.yaml` is unchanged.

#### Scenario: The agent gets no datastore setting

- **GIVEN** a db or app node
- **WHEN** `start-k3s-agent.sh` runs
- **THEN** no `20-datastore.yaml` drop-in is written and the agent's K3s configuration names no `cluster-init` or `etcd-arg`.

#### Scenario: A control node without a data disk refuses to start K3s

- **GIVEN** a control node where `/mnt/db1` is not a mount point
- **WHEN** `start-k3s-server.sh` runs
- **THEN** it exits non-zero with a message that names `/mnt/db1` and the datastore, before it installs or starts K3s
- **AND** `/var/lib/rancher/k3s` is not linked or moved, and no datastore drop-in is written.

#### Scenario: Existing commands keep working on an etcd-backed cluster

- **GIVEN** a small cluster provisioned with an etcd-backed server
- **WHEN** the operator installs and runs a kit, opens the observability dashboards, backs up and restores the cluster state, restarts the K3s server, and runs `down`
- **THEN** each works as on a sqlite-backed cluster
- **AND** after a K3s restart every node returns to Ready with the cluster's objects intact
- **AND** `down` flushes every backend and tears down as before; the etcd data and snapshots go with the control node.

### Requirement: up has a quiet option

`up`, `init` and `setup-instances` MUST accept `--quiet` (`-q`).  With it, the command MUST NOT print node output lines or notices, and MUST still print every event: each node's Ready line, every failure, replacements, control-plane health, the gate and the progress line.  `up`'s quiet mode MUST cover the node pipelines only, and MUST end when the last pipeline ends; the cluster-wide steps after them print as they do without it.  `init --up --quiet` MUST run its `up` in quiet mode.  `init --quiet` without `--up` MUST be refused before anything is written.  Without it, node output MUST be printed tagged with the node.

#### Scenario: A quiet up
- **WHEN** the user runs `up --quiet` on a cluster of 80 nodes
- **THEN** the console shows no setup or K3s script lines, and shows one Ready line per node and the progress line

#### Scenario: init passes quiet to up
- **WHEN** the user runs `init --up --quiet`
- **THEN** the `up` it runs prints no node output lines

#### Scenario: init refuses quiet without up
- **WHEN** the user runs `init --quiet` without `--up`
- **THEN** it fails naming `--quiet` and `--up`, and writes no cluster state

### Requirement: A node failure report carries the node's output tail

`Provision.NodeFailed`, `Provision.ControlNodeFailed` and `Provision.InstanceSetupFailed` MUST carry the failed node's last `Constants.NodeOutput.TAIL_LINES` output lines as structured data, and their console text MUST print those lines under the reason.  This MUST hold in quiet mode and in normal mode.  When a node was replaced, the tail MUST be the output of its last instance only.  A node with no output MUST print no tail.  A failed remote command's reason MUST be its one-line summary (the host and `Remote command failed (N): <command>`), not its output again; a failed join MUST keep the agent's log in its reason.  `setup-instances` MUST report a failed remote command of a setup, not only a failed setup script, as `Provision.InstanceSetupFailed` with its summary and the tail.  `Provision.NodesFailed` MUST print one line per node, with the first line of its reason.

#### Scenario: A quiet up shows a failed node's output
- **GIVEN** `up --quiet` and `setup_instance.sh` fails on db7 after printing lines
- **WHEN** db7 fails
- **THEN** stderr shows `db7 failed at setup: ...` followed by `last output of db7:` and db7's last output lines, and quiet mode has ended

#### Scenario: A replaced node's tail is from its last instance
- **GIVEN** db7's first instance fails setup and is replaced, and the replacement fails setup too
- **WHEN** db7 fails
- **THEN** its tail holds only lines the replacement printed

#### Scenario: The control node's failure carries its output
- **WHEN** the control node fails at its K3s server step
- **THEN** the `Provision.ControlNodeFailed` line is followed by the control node's last output lines

#### Scenario: The failure list is one line per node
- **GIVEN** db3 failed its join, with the agent's log in its reason
- **WHEN** `Provision.NodesFailed` is printed
- **THEN** db3's entry is one line, ending with the first line of its reason

### Requirement: A bring-up step stops its attempts within a bound

A step whose pipeline is interrupted MUST interrupt its running attempt and wait for it at most once, up to the attempt stop grace, and only when the attempt is still running.  An attempt still running after the grace MUST be reported as `Provision.AttemptAbandoned` and left behind.  A step whose instance ended MUST interrupt its attempt and return at once, without waiting, so the replacement starts.  Every attempt after the first MUST be marked in the node's output as `<step> attempt <N>` before it runs.

#### Scenario: An interrupted step with a stuck attempt
- **GIVEN** an attempt that ignores interrupts and a grace of 50 ms
- **WHEN** the step's pipeline is interrupted
- **THEN** the step is interrupted within about one second, and `Provision.AttemptAbandoned` names the node, the step and the attempt

#### Scenario: An ended instance does not wait
- **GIVEN** an attempt that ignores interrupts
- **WHEN** its instance ends
- **THEN** the step returns at once with the instance's end

#### Scenario: A retried step marks its attempts
- **WHEN** db1's setup succeeds on its third attempt
- **THEN** db1's output holds `setup attempt 2` before the second attempt's lines and `setup attempt 3` before the third's

### Requirement: A node that fails before it joins leaves no old Node behind

A database or application node that fails at a step before its node cleanup MUST delete the alias's Node object and its K3s node password when it fails, if an earlier instance of the alias may have registered them: the node was replaced in this `up`, or its first instance was launched in this `up`.  It MUST NOT delete them for a node `up` found running and never replaced, because they may be its own.  The Node's kubelet is gone, so it never posts status again, and the DaemonSet pods bound to it would fail the post-steps' rollout wait on a node already reported failed.  The node's failure MUST be reported (`Provision.NodeFailed`) before the deletion, which waits for the control plane's gate.  A deletion that fails MUST be added to the node's reason in `Provision.NodesFailed`; the node has failed either way.

#### Scenario: A replaced node fails at setup
- **GIVEN** app0 was found running and registered, and its setup fails on every instance
- **WHEN** app0 fails after its 2 replacements
- **THEN** app0's Node object and node password are deleted, and the observability rollout does not wait on app0

#### Scenario: A launched node fails before the gate opens
- **GIVEN** db1 was launched in this `up` and the control plane's gate is not open yet
- **WHEN** db1 fails at its image check
- **THEN** `db1 failed at image-check` is reported at once, and db1's old Node is deleted once the gate opens

#### Scenario: A found-running node fails with no replacement
- **WHEN** a found-running db1 fails at its image check
- **THEN** db1's Node object and node password are kept

### Requirement: The bring-up returns only after every pipeline has stopped

When the bring-up ends, by a control node failure or otherwise, it MUST NOT return while any node or control pipeline thread is still running, so nothing a stopped pipeline does (a state save among it) lands after `up` has gone on. The wait is bounded: a pipeline still running `Constants.Scale.PIPELINE_STOP_GRACE_SECONDS` after the bring-up ends MUST be reported as `Provision.PipelinesAbandoned` and left behind, so `up` never hangs on work that ignores its interrupt.

#### Scenario: The control node fails while a node is mid-step
- **GIVEN** db1 is in its setup step, which takes a moment to stop when interrupted
- **WHEN** the control node fails and the bring-up stops every pipeline
- **THEN** the bring-up returns only after db1's setup step has finished stopping

#### Scenario: A pipeline does not stop within the grace
- **GIVEN** db1's pipeline ignores its interrupt
- **WHEN** the bring-up ends and db1's pipeline is still running `Constants.Scale.PIPELINE_STOP_GRACE_SECONDS` later
- **THEN** `Provision.PipelinesAbandoned` names db1 and the grace, and the bring-up returns without it

### Requirement: The health monitor's stop is not an unhealthy sample

A health sample that ends after the monitor itself was stopped (it is marked stopped before its thread is interrupted, since the client may clear the interrupt) MUST NOT be recorded: it MUST NOT report `Provision.ControlPlaneUnhealthy` or change the latch.

#### Scenario: The bring-up ends during a sample
- **WHEN** the last pipeline ends while a health sample is in flight
- **THEN** no `Control plane unhealthy` line is printed

### Requirement: up brings each node up in its own pipeline

`up` MUST bring up each database and application node in its own pipeline.  The pipeline runs that node's steps in order: running with a public IP, status checks, SSH, setup, the Cilium node image check (Cilium only), registry TLS, join, registration and Ready.  A node MUST start its next step as soon as its own step finishes.  It MUST NOT wait for any other node, except where a step waits for the control plane (the workspace files, the registry certificate, the control-plane gate, a join permit).  Setup installs the workspace's `environment.sh`, which names db0, so no setup MUST start before the workspace files are written for every launched host.

The first launch MUST stay batched, as "up works with 1,000 database nodes" says.  A node's pipeline MUST start when the RunInstances call that launched it returns.  A node found by discovery MUST start at once.

The control node MUST run its own pipeline: running, status checks, SSH, the workspace files (once every launch call has returned), setup, Tailscale or the SOCKS tunnel, the registry certificate and its registry TLS, the K3s server and the kubeconfig, the CNI install, and the control-plane gate.  StorageClasses, the observability stack, AxonOps and the final rewrite of the workspace files MUST run once, after every node's pipeline has ended.

At most `Constants.Scale.HOST_CONCURRENCY` SSH sessions MUST be open at once across all pipelines.

`--no-setup` MUST end each pipeline after SSH.  `--hosts` MUST limit the database and application pipelines to the named hosts, and MUST NOT limit the control node's.

#### Scenario: A slow node does not hold back the others
- **GIVEN** an `up` of 10 db nodes where db4's setup takes much longer than the others'
- **WHEN** the other nodes finish setup
- **THEN** they go on to registry TLS, join and Ready while db4 is still in setup

#### Scenario: A node whose launch call returns first starts first
- **GIVEN** an `up` of 300 db nodes launched in several RunInstances calls
- **WHEN** the first call returns
- **THEN** that call's nodes start their pipelines before the later calls return

#### Scenario: The SSH session limit holds across pipelines
- **GIVEN** an `up` of 200 nodes
- **WHEN** their pipelines run SSH steps
- **THEN** no more than `Constants.Scale.HOST_CONCURRENCY` SSH sessions are open at any time

#### Scenario: Registry TLS waits for the certificate
- **GIVEN** a db node that reaches registry TLS before the control node has uploaded the registry certificate
- **WHEN** its registry TLS step starts
- **THEN** it waits until the certificate is uploaded, then configures the node

#### Scenario: --hosts limits the node pipelines only
- **WHEN** the user runs `up --hosts db2`
- **THEN** only db2's pipeline and the control node's pipeline run

#### Scenario: A small cluster ends as it does today
- **GIVEN** a cluster of 1 control, 3 db and 1 app node
- **WHEN** the user runs `up`
- **THEN** every node is Ready, the StorageClasses and the observability stack are deployed, and `up` exits zero, as before this change

### Requirement: No node joins before the control plane is ready

No database or application node MUST start its K3s agent before the control-plane gate is open.  The gate MUST open only when all of these hold:

- the API server answers its readiness check;
- the control node is registered;
- under Cilium, the Cilium operator has its desired ready replicas;
- under Cilium, every CRD the Cilium agent needs at the pinned Cilium version exists and is Established.

The gate MUST open once and stay open.  If it does not open within `Constants.Scale.GATE_TIMEOUT_SECONDS`, `up` MUST fail and name each condition that was still false.

#### Scenario: Agents wait for the Cilium CRDs
- **GIVEN** a Cilium cluster whose operator is running but has not yet established its CRDs
- **WHEN** db nodes reach their join step
- **THEN** none starts its K3s agent until every required CRD is Established

#### Scenario: A Flannel cluster's gate needs no Cilium
- **GIVEN** a `--cni=flannel` cluster
- **WHEN** the API server is ready and the control node is registered
- **THEN** the gate opens

#### Scenario: The gate times out
- **GIVEN** a Cilium operator that never becomes ready
- **WHEN** `Constants.Scale.GATE_TIMEOUT_SECONDS` passes
- **THEN** `up` fails, naming the operator as not ready and each CRD not yet Established

### Requirement: At most a fixed number of nodes join at once

At most `Constants.Scale.JOIN_CONCURRENCY` nodes MUST be in their join step at once.  A node MUST hold its join permit from the start of its K3s agent configuration until its Node object is registered, and MUST release it before it waits for Ready.  Starting the K3s agent MUST NOT block an SSH session until the agent has registered.  Registration MUST be read from the Kubernetes API.

#### Scenario: The join limit holds
- **GIVEN** an `up` of 80 nodes that reach their join step together
- **WHEN** they join
- **THEN** no more than `Constants.Scale.JOIN_CONCURRENCY` are in their join step at any time

#### Scenario: A permit is released at registration
- **GIVEN** a node whose Node object has registered but is not yet Ready
- **WHEN** another node is waiting for a join permit
- **THEN** the waiting node gets the permit without waiting for the first node to be Ready

#### Scenario: A stalled join holds no SSH session
- **GIVEN** a K3s agent that cannot register because the control plane is saturated
- **WHEN** its node waits for registration
- **THEN** no SSH session to that node stays open for the wait

### Requirement: up replaces a node whose step keeps failing

A node step that fails MUST be retried under that step's policy.  When its attempts run out, and the failure is one a new instance can fix, `up` MUST replace the node:

1. wait until the control plane is healthy;
2. terminate the old instance, and wait until EC2 reports it neither pending nor running;
3. check capacity and dry-run the launch for one instance;
4. launch one instance with the same alias, in the subnet for that alias's ordinal, with the same instance type, AMI, tags and volumes;
5. replace that alias's host in the cluster state with the new instance ID and addresses, in one atomic write, keeping one host per alias;
6. start the node's pipeline again;
7. before the replacement's first join attempt, delete the alias's Node object and its K3s node password, whatever step the old instance stopped at.  The old instance may have registered in this `up` or in an earlier one, so `up` MUST NOT skip this because the old instance did not reach its join step.  An instance launched in this `up` for an alias with no running instance MUST delete them the same way, before its first join attempt: an instance an earlier `up` started under that alias may have registered and since ended outside `up`.  An instance `up` found running MUST NOT delete them, because they may be its own.

A replaced instance MUST always be terminated before its replacement is launched.  An instance that EC2 ends on its own (shutting-down, terminated, stopping or stopped) during any step MUST be replaced at once, with no retry.  A Cilium node image check that finds the node fixes missing MUST NOT be replaced: it MUST fail `up`, as before.  An image check that could not run (its remote command failed) says nothing about the image, so it MUST be retried and replaced like any other node step.  A replacement launch that fails for capacity, or whose dry run is refused, MUST fail the node and start no further replacement for it.  Its old instance is already terminated, so `up` MUST report that node as having no instance left, not as a kept instance.  An interrupt of `up` before the old instance is terminated MUST stop the replacement with nothing terminated.  The control node MUST NOT be replaced: a control node step that fails after its retries MUST fail `up` at once.  Every instance launched so far MUST stay running and recorded.

#### Scenario: A step that fails once is retried
- **GIVEN** a db node whose registry TLS step fails once and then succeeds
- **WHEN** its pipeline runs
- **THEN** the node becomes Ready with no replacement

#### Scenario: A node whose setup keeps failing is replaced
- **GIVEN** db5, whose setup fails on every attempt
- **WHEN** its attempts run out
- **THEN** db5's instance is terminated
- **AND** a new instance named db5 is launched in db5's subnet after a capacity check and dry run for one instance
- **AND** the cluster state holds db5 once, with the new instance ID and addresses
- **AND** db5's pipeline starts again from the running step, while the other nodes go on

#### Scenario: A registered node is removed from K3s before its replacement joins
- **GIVEN** db7, which registered and then failed to become Ready on every attempt
- **WHEN** it is replaced
- **THEN** the Node object db7 and its K3s node password are deleted before the new db7 joins
- **AND** the new db7 registers under the same name

#### Scenario: A node whose instance ended between two runs of up joins under its name
- **GIVEN** db2 registered in an earlier `up`, and its instance was then terminated outside `up`
- **WHEN** `up` runs again and launches a new db2
- **THEN** the Node object db2 and its K3s node password are deleted before the new db2 first joins
- **AND** the new db2 registers under the same name with no replacement
- **AND** no node `up` found running has its Node object or node password deleted

#### Scenario: An instance killed mid-setup is replaced
- **GIVEN** db2's instance is terminated outside `up` while its setup runs
- **WHEN** `up` sees the instance end
- **THEN** db2 is replaced with no retry of setup, and the other nodes are not interrupted

#### Scenario: An AMI missing the Cilium node fixes is not replaced
- **GIVEN** a Cilium cluster whose node fails the node image check
- **WHEN** the check fails
- **THEN** `up` fails naming the node and the missing files, and no replacement is launched

#### Scenario: An image check that cannot run is retried and replaced
- **GIVEN** a Cilium cluster whose node's image check command fails over SSH (no exit status)
- **WHEN** the check still cannot run after its retries
- **THEN** the node is replaced like any other failed step, and no missing-fixes failure is reported

#### Scenario: A control node failure fails up
- **GIVEN** a control node whose K3s server does not start after its retries
- **WHEN** the step fails
- **THEN** `up` fails at once, naming the step, and makes no replacement of the control node
- **AND** every other node's pipeline stops, and every launched instance stays running and recorded

### Requirement: Replacements are limited

`up` MUST replace one node at most `Constants.Scale.MAX_NODE_REPLACEMENTS` (2) times, so one alias uses at most 3 instances.  In all, `up` MUST make at most the larger of `Constants.Scale.MIN_CLUSTER_REPLACEMENTS` (3) and `Constants.Scale.CLUSTER_REPLACEMENT_FRACTION` (5%) of the node count, rounded up.  A node that needs a replacement past either limit MUST fail.  Its last instance MUST be kept running and recorded in the cluster state, for debugging.  The other nodes and the shared steps that follow them MUST still finish; then `up` MUST exit non-zero, naming each failed node and the step it failed.  A re-run of `up` MUST send it through its pipeline again.

#### Scenario: The cluster limit scales with the node count
- **WHEN** `up` brings up 3, 20, 80 or 1,000 database and application nodes
- **THEN** the cluster replacement limit is 3, 3, 4 or 50

#### Scenario: A node runs out of replacements
- **GIVEN** db9, whose setup fails on every instance
- **WHEN** it has been replaced `Constants.Scale.MAX_NODE_REPLACEMENTS` times and fails again
- **THEN** db9 fails, its last instance is kept, and `up` exits non-zero naming db9 once the other nodes finish

#### Scenario: A fault every node has stops at the cluster limit
- **GIVEN** an `up` of 80 nodes whose setup fails on every node
- **WHEN** the cluster replacement limit is reached
- **THEN** no further replacement is launched, and `up` fails naming the failed nodes

### Requirement: up watches control-plane health while nodes join

From the K3s server's start until the last node's pipeline ends, `up` MUST sample the control plane every `Constants.Scale.HEALTH_SAMPLE_INTERVAL_SECONDS`.  A sample is the latency of a minimal `get nodes` request and the growth of the API server's rejected-request count since the last sample.  The control plane MUST be unhealthy when a sample's latency exceeds `Constants.Scale.HEALTH_LATENCY_LIMIT_MS`, its rejection growth exceeds `Constants.Scale.HEALTH_REJECTION_LIMIT`, or the API cannot be reached.  It MUST be healthy again after `Constants.Scale.HEALTH_RECOVERY_SAMPLES` healthy samples in a row.

While the control plane is unhealthy, `up` MUST NOT give out a join permit and MUST NOT start a replacement.  A join or Ready step that times out while it is unhealthy MUST NOT count against its node.  `up` MUST report the change to unhealthy and the change back to healthy, once each.  If the control plane stays unhealthy for `Constants.Scale.HEALTH_UNHEALTHY_TIMEOUT_SECONDS`, `up` MUST fail, naming the last sample.  `up` MUST NOT restart K3s itself.

#### Scenario: An unhealthy control plane stops joins and replacements
- **GIVEN** nodes waiting to join, and a node due for replacement
- **WHEN** a sample shows the API server rejecting requests above the limit
- **THEN** no join permit is given out and no replacement starts, and `up` reports the control plane unhealthy with the latency and rejection count

#### Scenario: The control plane recovers
- **GIVEN** an unhealthy control plane
- **WHEN** `Constants.Scale.HEALTH_RECOVERY_SAMPLES` healthy samples follow in a row
- **THEN** `up` reports it healthy, with how long it was unhealthy, and joins resume

#### Scenario: A join timeout while unhealthy is not the node's fault
- **GIVEN** a node whose registration times out while the control plane is unhealthy
- **WHEN** the control plane recovers
- **THEN** the node's join runs again without counting a failed attempt or a replacement

#### Scenario: A control plane that never recovers fails up
- **GIVEN** a control plane unhealthy for `Constants.Scale.HEALTH_UNHEALTHY_TIMEOUT_SECONDS`
- **WHEN** that time passes
- **THEN** `up` fails, naming the last latency and rejection count

### Requirement: up reports each node's progress

`up` MUST emit typed events for each node step's start, completion and failure, each replacement's start and completion, each node's readiness, the control-plane gate, and each control-plane health change.  Step start and completion events MUST NOT be printed to the console.  Every other event in this requirement MUST be printed.  While pipelines run, `up` MUST print a progress line every `Constants.Scale.PROGRESS_INTERVAL_SECONDS` with the elapsed time, the number of nodes in each step, the joins in flight against the limit, and the counts of Ready, replaced and failed nodes and the control-plane state.

#### Scenario: The progress line names where every node is
- **GIVEN** an `up` of 80 nodes in which 16 are joining, 49 are Ready and 15 are in setup
- **WHEN** a progress interval passes
- **THEN** `up` prints one line with the elapsed time and those counts

#### Scenario: A replacement is reported
- **WHEN** a node is replaced
- **THEN** `up` prints the alias, the old instance ID, the failed step and the reason, then the new instance ID and private IP

#### Scenario: Step events reach Redis but not the console
- **GIVEN** `EASY_DB_LAB_REDIS_URL` is set
- **WHEN** a node starts and completes a step
- **THEN** the Redis channel receives both events, and the console prints neither

### Requirement: init on a managed target checks the request before any AWS change

On a managed target (one whose plugin binds `ClusterProvisioning`; today AWS EKS), `init` SHALL refuse, each with a message that names the option, the VM-only options: `--app` above 0, `--app.instance-type` (and its `--stress-instance` alias), `--vpc`, `--ami`, `--cidr`, `--cni`, the `--ebs.*` options, the Spark and OpenSearch options, and `--no-tailscale`.  Until the observability stack runs on a managed target, `init` SHALL also refuse `--tenant`, `--redirect-telemetry` and each `--redirect-*-endpoint` option.  `init` SHALL accept `--open` and `--no-open` and pass the choice to the target, with no choice when neither is given; on AWS EKS they pick the public endpoint's addresses (see the networking spec).  It SHALL refuse `init --clean` while the state records infrastructure.  It SHALL record the network mode `direct`, the target's init settings and node architectures from the database instance type.

On AWS EKS, the cluster is named `edl-eks-<name>-<id8>`, where `id8` is the first 8 characters of the cluster id, and its node group and launch template `edl-eks-<name>-<id8>-db`; the `edl-eks-` prefix is what the IAM policy's cleanup statements match on the resources EKS makes.  `init` SHALL refuse a name that does not start with a letter or digit, holds a character other than `A-Z`, `a-z`, `0-9`, `_` and `-`, or makes the node group name longer than 100 characters, before any AWS call.  The zones SHALL default to `a,b,c`, and fewer than two zones SHALL be refused, because EKS needs two.  An x86 instance type SHALL use the AMI type `AL2023_x86_64_STANDARD` and an arm one `AL2023_ARM_64_STANDARD`.

#### Scenario: A VM-only option is refused

- **GIVEN** an AWS EKS profile
- **WHEN** the user runs `init --app 1`, or `init` with `--app.instance-type`, `--vpc`, `--ami`, `--cidr`, `--cni`, an `--ebs.*` option, a Spark or OpenSearch option, `--no-tailscale`, `--tenant`, or a `--redirect-*` option
- **THEN** `init` fails with a message that names the option, and writes no state

#### Scenario: A bad cluster name is refused

- **GIVEN** an AWS EKS profile
- **WHEN** the user runs `init` with a name that holds a `.`, or one that makes the node group name 101 characters
- **THEN** `init` fails with the name rule before any AWS call

#### Scenario: One zone is refused

- **GIVEN** an AWS EKS profile
- **WHEN** the user runs `init --azs a`
- **THEN** `init` fails, saying that EKS needs at least two zones

### Requirement: up on a managed target records each resource before it creates it

On AWS EKS, `up` SHALL record every resource name in the state (`AwsEksInfrastructure`) before its first create call, and save it to disk at once, so a failed or interrupted `up` leaves every name for `down`.  Each step SHALL look up its resource first, so a second `up` resumes: a cluster that is `CREATING` or `UPDATING` is waited out, a `FAILED` cluster fails `up` with a message that says to run `down`, a node group in `CREATE_FAILED` is deleted and made again, and a detached role policy is attached again.  `up` SHALL make, in order, the cluster and node IAM roles (`edl-eks-<id8>-cluster` and `edl-eks-<id8>-node`), the launch template, the VPC, the cluster (endpoint public and private, access mode `API`, standard support, logging off), the caller's access entry, and the node group, sized to the node count.  It SHALL then create the `easy-db-lab-admin` ServiceAccount, bound to `cluster-admin`, wait for its token, write the workspace kubeconfig with that token (mode 0600), and wait until the node count of nodes are `Ready`.  An EKS state has no `s3Bucket`, so it is not backed up.

Every resource `up` makes SHALL carry the user's tags, the marker tags, the cluster id tag and `Owner=<profile email>`.  The launch template's tag specifications SHALL carry them to the `instance`, `volume` and `network-interface`, which the node group does not copy.

#### Scenario: up resumes an interrupted cluster

- **GIVEN** an `up` that was stopped while the EKS cluster was `CREATING`
- **WHEN** the user runs `up` again
- **THEN** `up` waits for the cluster, creates no second cluster, and ends with the node count of `Ready` nodes

#### Scenario: A failed create leaves the name recorded

- **GIVEN** an EKS workspace after `init`
- **WHEN** a create call of `up` fails
- **THEN** `state.json` on disk already names that resource, so `down` can remove it

#### Scenario: The nodes carry the user's tags

- **GIVEN** `init --tag embark_offhours=off` on an AWS EKS profile
- **WHEN** `up` makes the cluster
- **THEN** the cluster, node group, roles, VPC, instances and EBS volumes carry `embark_offhours=off` and `Owner`

### Requirement: down on a managed target removes resources in dependency order

On a managed target, `down` SHALL refuse `--all`, `--packer` and a VPC id, then confirm as on a VM target, then tear down.  A dry run SHALL list the recorded resources and only describe them.  On AWS EKS, `down` SHALL first wait for a cluster or node group that is `CREATING` or `UPDATING` to settle, because EKS refuses a delete meanwhile.  It SHALL then delete each resource once the resources it depends on are gone; a resource that is not found counts as gone:

| Resource | Deleted only when gone |
|---|---|
| Node group (delete, wait until gone) | nothing |
| Cluster (delete, wait until gone) | node group |
| Launch template | node group |
| Node role, with its instance profiles | node group |
| Cluster role | cluster |
| VPC: the recorded id, or each VPC with the cluster id tag, with its network interfaces | node group and cluster |

A failed step, and every step that depends on it, SHALL be listed as remaining, and their records SHALL stay in the state.  With nothing remaining, `down` SHALL delete the workspace kubeconfig and clear the infrastructure; otherwise it SHALL keep both and fail with the list.

#### Scenario: A failed node group delete stops what depends on it

- **GIVEN** an EKS cluster whose node group delete fails
- **WHEN** the user runs `down`
- **THEN** no cluster, launch template, role or VPC delete is made, `down` fails listing all six, and every record stays

#### Scenario: A failed launch template delete does not stop the rest

- **GIVEN** an EKS cluster whose launch template delete fails
- **WHEN** the user runs `down`
- **THEN** both roles and the VPC are deleted, and `down` fails listing only the launch template

#### Scenario: down right after an interrupted up

- **GIVEN** an `up` that was stopped while the cluster or the node group was `CREATING`
- **WHEN** the user runs `down`
- **THEN** `down` waits for it to settle, removes everything, and deletes the kubeconfig

### Requirement: status on a managed target asks the provider

On a managed target, `status` SHALL print the target's sections, then the node list (name, `Ready`, instance type, zone, each column as wide as its widest value) and a line that counts the `Ready` nodes out of the database node count `init` recorded, so a node that never joined shows, read through the workspace kubeconfig, or `no kubeconfig yet` when the file is missing.  A node list that cannot be read (a kubeconfig that cannot be parsed, or an API that does not answer) is one line that starts `the nodes cannot be listed:` and gives the reason, and `status` still exits 0.  On AWS EKS the sections are the cluster (name, status, version, support type, endpoint), the node group (status, desired size, instance type, health issues; EKS reports no ready count, so the node list's count shows it) and the network (the VPC id), each read from AWS; with nothing recorded, one line says so.

#### Scenario: status before up

- **GIVEN** an EKS workspace after `init` and before `up`
- **WHEN** the user runs `status`
- **THEN** it prints `Nothing recorded yet: run 'up' to create the EKS cluster.` and `no kubeconfig yet`

#### Scenario: status while the cluster is created

- **GIVEN** an EKS cluster that is `CREATING` and has no node group yet
- **WHEN** the user runs `status`
- **THEN** it prints the cluster's status as AWS reports it and no node group section values

#### Scenario: status with a node missing

- **GIVEN** an EKS workspace whose `init` recorded 3 database nodes, and a cluster with 2 nodes, both `Ready`
- **WHEN** the user runs `status`
- **THEN** the node list ends with `Ready: 2 of 3 nodes`

## Success Criteria

- Users can provision a 3-node cluster in under 10 minutes from command execution.
- Cluster teardown removes all AWS resources within 5 minutes.
- New users can create their first cluster by following documentation in under 30 minutes.
- System supports at least 5 concurrent database nodes per cluster.

## Assumptions

- AWS region defaults to us-west-2 for pre-built AMIs; other regions require building a custom AMI.
- Instance types are selected for cost-effective testing, not production workloads.
- Security groups are configured for lab use with appropriate access controls.
- Lab data is ephemeral by default; backup/restore is user-initiated.
- Users are responsible for monitoring AWS costs; the tool provides teardown commands.
