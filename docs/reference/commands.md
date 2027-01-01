# Command Reference

Complete reference for all easy-db-lab commands.

## Global Options

| Option | Description |
|--------|-------------|
| `--help`, `-h` | Shows help information |
| `--vpc-id` | Reconstruct state from existing VPC (requires ClusterId tag) |
| `--force` | Force state reconstruction even if state.json exists |

---

## Workspace Files

Run every command from the cluster's workspace directory. Cluster files (`state.json`, `kubeconfig`,
`environment.sh`, `setup_instance.sh`, `cassandra-jmx-rules.yaml`, `axonops-workbench.json`, `authorized_keys/`,
`profiles/`, `logs/`) are read and written in that directory,
and nothing is created in any other place. A command run where no `state.json` exists fails with
"No cluster state at <absolute path>. Run the command from the cluster's workspace, or run 'init' there first."
A path you type as an argument (for example `upload-keys <dir>`) resolves against the directory you ran
the command from.

## Profile Commands

Profile inspection and setup. Not to be confused with `cassandra profile`, which controls runtime
profiling of a running cluster.

### profile

Parent command for the profile group. Run without a subcommand to list what is available.

```bash
easy-db-lab profile
```

### profile show

Report the active profile: its name, its directory, and the settings it holds.

```bash
easy-db-lab profile show
```

Reads only the profile directory, so it runs from anywhere — no cluster workspace needed. It prints
the profile name, its directory and file (`profile.yaml`), then `email`, `destination`, and the
destination's settings: `region`, `credentials`, `keyName`, `accountBucket` and `sshTransport`
(`direct` or `ssm`). AxonOps and Tailscale follow, as `ENABLED` or `DISABLED`.

Secret values are never printed. `credentials` shows only the form: `aws-profile <name>`, or
`access-key` with neither the key nor the secret.

A profile made by an earlier release (`settings.yaml` only) is converted to `profile.yaml` when
`profile show` reads it, as by any other command; `settings.yaml` is left unchanged.

The profile reported is the active one, from the first source that names it: `EASY_DB_LAB_PROFILE`,
the workspace's `state.local.json`, `~/.easy-db-lab/default-profile` (written by `profile use --global`), and
the built-in `default`. The first line names the source (`Profile:   staging (from EASY_DB_LAB_PROFILE)`).
A profile file that cannot be read is named, with the way to fix it.

```bash
EASY_DB_LAB_PROFILE=staging easy-db-lab profile show
```

If the profile is not set up (no `profile.yaml`, and no earlier `settings.yaml` holding credentials), the command says so and points at `easy-db-lab profile
setup`. If the file is present but unreadable, it reports that instead, naming the file.

### profile use

Bind the current directory to a saved profile: write the directory's `state.local.json`. With
`--global` (or `--default`), make the profile the default for every unbound directory instead: write
its name to `~/.easy-db-lab/default-profile`.

```bash
easy-db-lab profile use lab
easy-db-lab profile use --global lab
```

The name must be a saved profile; any other name is refused with the list of saved ones. A
workspace's profile never changes: a directory already bound to another profile, one whose
`state.local.json` cannot be read, or one that holds a `state.json` with no `state.local.json` is
refused and left as it was. A directory already bound to the profile is left as it was. In a
directory with no `state.json`, `clean` removes the binding. `profile use --global` runs when
`default-profile` cannot be read, so it repairs that file.

### profile setup

Set up a profile interactively. With `--name`, it sets up that profile, whatever the other sources
name; without it, the active profile.

```bash
easy-db-lab profile setup
easy-db-lab profile setup --name lab
easy-db-lab profile setup --overwrite
```

Setup never changes the default profile. When the profile is not the default, it prints the
`profile use --global` command that makes it one. In the REPL, whose profile is fixed when it starts, a
`--name` other than the REPL's profile is refused; restart the REPL to set up another profile.

For a new profile, setup first picks the destination. With one enabled destination it prints it (`Destination: AWS`); with more, it asks, and Enter picks the first complete one. A preview destination is enabled only when `EASY_DB_LAB_PREVIEW_DESTINATIONS` names its type (a comma-separated list, or `all`); an unknown entry fails a new profile's setup, or `init` on a preview, and lists the known types; `init` on a complete destination never reads the variable. A saved profile is reviewed on its own destination and the variable is not read. See [Setup](../getting-started/setup.md).

Setup asks your email first, then the destination's own questions, and, for a destination whose nodes are VMs (AWS is one), the optional AxonOps and Tailscale settings last.

`--overwrite` starts a saved profile again. It first warns that changing the profile's destination or region makes every command, `down` included, refuse to run in a workspace bound to the profile, so tear down that profile's clusters first. It then asks `Start profile <name> (<destination>) again? (yes/no)`; the default is `no`, which changes nothing. Starting again creates a new key pair, which replaces `secret.pem`, and clusters running on the old key pair become unreachable. The account bucket stays when the account and the region are the same, so the profile keeps reaching its data. When the region or the account changes, setup creates a new bucket; the old bucket stays in its account with its data, but the profile no longer points at it. On `yes`, setup asks every question, the optional AxonOps and Tailscale ones included, with no saved value as its default and replaces `profile.yaml`; other files in the profile directory, such as `cassandra_versions/`, stay. If the S3 ownership check fails with an error that is not an answer about the bucket (a transient S3, STS or network error), setup stops and the old profile stays as it was; run the command again. With `--name`, give both: `profile setup --name lab --overwrite`.

For AWS, it guides you through:

- AWS credentials collection
- AWS credential validation
- SSH transport selection (`direct` or `ssm`; see [SSH over SSM Session Manager](../user-guide/network-connectivity.md#ssh-over-ssm-session-manager))
- Key pair generation
- IAM role creation
- Packer VPC infrastructure setup
- AMI validation/building

### show-iam-policies

Display IAM policies with your account ID populated.

```bash
easy-db-lab show-iam-policies [policy-name]
```

**Aliases:** `sip`

| Argument | Description |
|----------|-------------|
| `policy-name` | Optional filter: `ec2`, `iam`, `emr` or `opensearch` |

To create the policies and attach them to an IAM user, group, or role, see [Applying the Policies](../getting-started/setup.md#applying-the-policies).

### build-image

Build both base and Cassandra AMI images.

```bash
easy-db-lab build-image [options]
```

| Option | Description | Default |
|--------|-------------|---------|
| `--arch` | CPU architecture (AMD64, ARM64) | AMD64 |
| `--region` | AWS region | (from profile) |

---

## Cluster Lifecycle Commands

You can run several commands in one workspace at once, for example `spark init` in one terminal
while `opensearch start` runs in another. Each command saves only its own changes to `state.json`,
so none of them loses what another one saved. While a command saves, it holds the lock file
`state.json.lock` for a moment. A command that waits more than 30 seconds for that lock fails and
changes nothing; run it again once the other command is done.

### init

Initialize a directory for easy-db-lab.

```bash
easy-db-lab init [cluster-name] [options]
```

`init` refuses, before it checks an option or writes a file, when the active profile's destination is a preview that `EASY_DB_LAB_PREVIEW_DESTINATIONS` does not name, or a destination whose `init` is not available yet. The directory stays bound to the active profile, as after any failed `init`.

The cluster name is the positional argument. `--name` is not an option: `init --name my-cluster`
fails at parse time and names the form `init my-cluster`.

Use a new, empty directory as the workspace, for example under `clusters/`. `init` fails, and
writes nothing, in a directory that already has a `bin/` file or directory: easy-db-lab writes its
tool wrappers into the workspace's `bin/`. This also keeps a source checkout from being used as a
workspace. With `--clean`, the check runs after the cleanup, which removes a `bin/` that holds only
easy-db-lab's wrappers.

The database and application node groups are configured through a namespaced
`--db.*` / `--app.*` scheme. Every pre-existing flag continues to work as an
**alias** carrying its established default. When both a namespaced option and its
legacy alias are supplied for the same setting, **the namespaced option always
wins**, regardless of the order they appear on the command line.

Architecture is no longer a flag. Each node group's CPU architecture is derived
automatically from that group's resolved instance type at `init` time (via the
EC2 `DescribeInstanceTypes` `SupportedArchitectures` field) and persisted per
group in cluster state. A cluster whose database and application groups have
different architectures is provisioned correctly, each group booting from the
AMI for its own architecture. An instance type whose architecture cannot be
determined fails at `init`, before any instance is created.

| Option | Description | Default |
|--------|-------------|---------|
| `--db.count` (alias `--db`, `--cassandra`, `-c`) | Number of database instances | 3 |
| `--app.count` (alias `--app`, `--stress`, `-s`) | Number of application instances | 0 |
| `--db.instance-type` (alias `--instance`, `-i`) | Database instance type | i7i.xlarge |
| `--app.instance-type` (alias `--stress-instance`, `-si`) | Application instance type | c8id.2xlarge |
| `--azs`, `-z` | Availability zones (e.g., `a,b,c`), at most 8: the VPC is split into eight equal subnets, one per zone | `a,b,c` |
| `--ebs.type` | EBS volume type (NONE, gp2, gp3, io1, io2) | NONE |
| `--ebs.size` | EBS volume size in GB | 256 |
| `--ebs.iops` | EBS IOPS (gp3 only) | 0 |
| `--ebs.throughput` | EBS throughput (gp3 only) | 0 |
| `--ebs.optimized` | Enable EBS optimization | false |
| `--until` | When instances can be deleted | tomorrow |
| `--ami` | Override AMI ID | (auto-detected) |
| `--open` / `--no-open` | Unrestricted SSH access on a VM cluster. On a managed cluster (AWS EKS) the API endpoint is open by default, and `--no-open` narrows it to this machine's address | false (VM), open (EKS) |
| `--tag` | Custom tags (key=value, repeatable) | - |
| `--vpc` | Use an existing VPC ID. The VPC is yours: `down` removes only the instances, subnets, security group, internet gateway and default route this cluster created in it (found by the cluster's `ClusterId` tag), and never deletes the VPC or anything else in it | - |
| `--cidr` | VPC CIDR block, for example `10.14.0.0/16`. It must be `/25` or larger (it is split into eight equal subnets, `/19` each for a `/16`), name its prefix length, and be in network form: `10.0.0.0` (no prefix) and `10.0.0.5/16` (host bits set) are rejected before any AWS call. See [Network Connectivity](../user-guide/network-connectivity.md) | (a random unused `10.X.0.0/16`) |
| `--cni` | Pod-network CNI: `flannel` (K3s built-in overlay) or `cilium` (ENI native routing). See [Pod Networking (CNI)](../user-guide/networking.md) | cilium |
| `--tenant` | Observability tenant the cluster's traces, profiles, metrics, logs and annotations belong to. Must match `^[a-z][a-z0-9_-]{0,62}$`; checked before anything is created. Fixed for the life of the cluster. See [Where observability data is stored](../user-guide/monitoring.md#where-observability-data-is-stored) | default |
| `--up` | Auto-provision after init | false |
| `--quiet`, `-q` | With `--up`: run `up --quiet`. Refused without `--up` | false |
| `--clean` | Remove existing config first. Refused while AWS still shows infrastructure for the workspace's cluster: run `down` first | false |

### setup-instances

Run the setup scripts on every node again. Each line a node prints is tagged with the node, as in `up`.

```bash
easy-db-lab setup-instances [--quiet]
```

| Option | Description |
|--------|-------------|
| `--quiet`, `-q` | Hide what each node's scripts print. A failed node's error still shows its last output |

### up

Provision AWS infrastructure.

```bash
easy-db-lab up [options]
```

| Option | Description |
|--------|-------------|
| `--no-setup`, `-n` | Skip K3s setup and AxonOps configuration |
| `--quiet`, `-q` | Hide what each node's scripts print while the nodes come up. Ready lines, progress lines and failures still print, and a failed node's error still shows its last output. The cluster-wide steps after the nodes print as usual |

Each line a node's script prints is shown as it arrives, tagged with the node:

```
[db3] Installing packages
[db3] E: Unable to locate package foo
```

When a node fails, its error ends with `last output of <node>:` and the last 30 lines its last instance printed, indented, also with `--quiet`. Lines it wrote to stderr start with `stderr: `.

Creates: VPC, EC2 instances, K3s cluster. Configures the account S3 bucket for this cluster and re-applies its bucket policy. Deploys the [account compactor](../user-guide/compactor.md) pod with the observability stack.

Before it launches any instance, `up` checks that the account can hold the new instances: the
availability zone count, each instance type's zone offerings, the On-Demand standard vCPU quota,
the network interface quota, the free subnet addresses, and a `RunInstances` dry run of each
node type. Only the instances still to launch are counted. See
[Large Clusters](../user-guide/large-clusters.md).

`up` fails fast. If any provisioning step fails — EC2 setup, K3s, node registration, the
`local-storage`/`local-storage-wfc` StorageClasses, the observability stack, Tailscale, and so
on — the command exits non-zero and stops rather than continuing with a partially-provisioned
cluster. EC2 instances that were already launched are left running; there is no automatic
rollback. Reclaim them with `easy-db-lab down`, fix the underlying issue, and re-run `up`.

### down

Shut down AWS infrastructure.

```bash
easy-db-lab down [vpc-id] [options]
```

| Argument | Description |
|----------|-------------|
| `vpc-id` | Optional: specific VPC to tear down. With no cluster state, `down` reads the VPC's tags: a VPC tagged `easy_cass_lab=1` with a `ClusterId` (ownership is read from the legacy key only; `easy_db_lab=1` is written but not read yet) (or the packer VPC, which has the marker and its name) was created by easy-db-lab and is deleted whole; any other VPC is kept, and only the resources in it that carry an easy-db-lab `ClusterId` tag are removed, for every easy-db-lab cluster in it, since no state names one |

| Option | Description |
|--------|-------------|
| `--all` | Tear down all VPCs tagged `easy_cass_lab=1`. easy-db-lab tags everything it creates with both `easy_cass_lab=1` and `easy_db_lab=1`; `--all` searches on the first, so VPCs created before the second existed are found too |
| `--packer` | Tear down the packer infrastructure VPC |
| `--force` | Skip the pre-teardown save and tear down anyway; the signals not yet in S3 are listed before the confirmation prompt |
| `--dry-run` | Preview the resources that would be deleted and change nothing: the cluster state, the SOCKS tunnel and the Tailscale device are left as they are, and the command exits 0. With no cluster state, or a state that records no VPC and no Tailscale device, it reports that there is nothing to tear down and exits non-zero, as `down` does, and still changes nothing. When the VPC is already gone and only the control node's Tailscale device is left, it reports that the device would be removed |

**Save before teardown.** When you tear down the current cluster, `down` first previews the resources and asks for confirmation. The save stops Loki, Mimir and the OTel collector, so it runs only once the teardown is going ahead: a declined prompt, `--dry-run`, or a VPC with nothing left in it stops nothing. Then `down` saves everything the cluster holds that is not yet in S3, before it removes any infrastructure. The save has two phases.

Phase A runs in order:

1. Every Grafana annotation is mirrored to Loki. Loki accepts only entries from the last 8760 hours to 24 hours ahead; an annotation outside that window is skipped with a warning naming its id, and it stays in the annotations backup.
2. The OTel collector is stopped: its DaemonSet is deleted and `down` waits until its pods are gone. The collector is the only sender to Tempo, and its shutdown sends its last batches to Loki, Mimir and Tempo while they still accept writes. If the collector is already gone, this step succeeds.

Phase B runs every step at the same time, so the save takes about as long as its slowest step:

- **Logs.** Loki's ingester is stopped with a synchronous flush, which answers only once every open chunk is in S3. Then Loki is scaled to 0 and `down` waits for its pod to go, which builds and uploads its index. If the mirror failed, the Loki flush does not run and Loki keeps running.
- **Metrics.** Mimir's ingester is stopped, which cuts and ships every block it holds before it answers, and Mimir is scaled to 0.
- **Traces.** `down` reports that the Tempo drain has started, with its timeout. It waits until Tempo holds no live trace and its count of created traces stops changing, then until every block on the control node's disk carries its `flushed` marker, which Tempo writes only once the block is in S3. Tempo is never stopped or restarted. This step times out after 5 minutes.
- **Profiles.** Nothing to do: Pyroscope writes each batch to S3 before it accepts it. `down` reports this.
- **Annotations.** The Grafana annotations are backed up to `grafana/annotations/<tenant>/` in the account bucket.

Every step has a timeout. `down` only flushes, waits for the flush to finish, and refuses to tear down if it did not finish; it runs no other check. A redirect cluster has no local backends, so it skips both phases.

**Stop on failure.** Every Phase B step runs to completion, and a failed step never stops another. If any step failed or timed out, `down` then stops. It removes no infrastructure, because tearing down would destroy the data that is not yet in S3. It does not start Loki, Mimir or the collector again, retry a step, or undo anything: each backend stays as its step left it, and its write-ahead log and local blocks stay on the control node's disk. The report names every failed signal with its step and cause, the state of each workload (running, ingester stopped, scaled to 0, or deleted), and `down --force`. A step that could not reach the cluster at all (K3s never started, the SOCKS tunnel is down, there is no kubeconfig) is reported as "could not reach the cluster" with its error, and its workload as "not reached": `down` reports a workload as stopped or deleted only when its step got an answer, or may have, as after a timeout. `down` exits with a non-zero status.

**Logs and metrics are recorded as they finish.** The Loki and Mimir flushes stop their backends and cannot run twice, so each is recorded in the cluster state the moment it succeeds, with the time it finished. A `down` that fails or is interrupted keeps these records. Run `down` again and it reports them as already saved, skips them, and runs the collector stop, the Tempo drain, the profiles report and the annotations backup again. `up` clears the record, so the next `down` saves the new data.

**A teardown that fails after the save restores nothing.** If removing the infrastructure fails, `down` reports the failure: Loki and Mimir stay at 0 and the collector stays deleted. A save of every signal is recorded in the cluster state before any infrastructure is removed. Run `down` again to finish: it reports every signal as already saved, skips the whole save without connecting to the control node, and goes straight to the teardown.

**Nothing is deleted.** `down` sets no S3 lifecycle, expiry or retention rule on any bucket and deletes no object that holds your data. With `--all`, a per-cluster data bucket is deleted only when it is already empty. A data bucket that still holds objects is left as it is, and `down` reports it as kept, with S3's reason.

**`--force` skips the save.** Pass `--force` to skip both phases and tear down anyway. With the teardown preview, before the confirmation prompt, `down --force` lists the signals it will not save: logs and metrics unless an earlier `down` saved them, then traces and annotations. After a save of every signal, it lists none. Profiles are never listed. Use it only when the backends are already stopped or gone, or when you do not need the data.

**Exit status.** `down` exits 0 only when the teardown succeeds. It exits non-zero when the save stops it, when the teardown completes with errors, and when you decline the confirmation prompt.

### clean

Clean up generated files from the workspace.

```bash
easy-db-lab clean
```

It deletes `state.json` and its lock file `state.json.lock`. In `bin/` it deletes only the tool
wrappers and their marker, and removes `bin/` only when nothing else is left in it.

### socks start

Start the SOCKS5 tunnel to the cluster, or reuse the one that runs, record its port for the tool
wrappers and `env.sh`, and print the port for browser setup.

```bash
easy-db-lab socks start
```

On a Tailscale cluster it starts nothing and says that no tunnel is needed. See
[SOCKS Proxy](../user-guide/network-connectivity.md#socks-proxy-alternative).

### socks stop

Stop the SOCKS5 tunnel and remove its port from the record, without tearing the cluster down.
Wrapped tools then fail with a pointer to `socks start` until the tunnel starts again.

```bash
easy-db-lab socks stop
```

If the tunnel process does not end after `socks stop` asks and then forces it to, `socks stop` prints its PID and exits non-zero.  The PID and port stay recorded, so stop the process with `kill <pid>` and run `socks stop` again.  If no tunnel runs, `socks stop` says so and succeeds.

### ingress allow

Allow SSH (tcp, port 22) to the cluster from an IPv4 address or CIDR.  Run it from the cluster's workspace.  It adds one rule per value to the cluster's security group.

```bash
easy-db-lab ingress allow                                   # this machine's public IP
easy-db-lab ingress allow --cidr 203.0.113.7                # one address, as 203.0.113.7/32
easy-db-lab ingress allow --cidr 203.0.113.7 --cidr 198.51.100.0/24
```

| Option | Description |
|--------|-------------|
| `--cidr` | An IPv4 address or CIDR. A bare address means `/32`. Repeat it for more than one value. With no `--cidr`, the command uses this machine's detected public IP. |

Use it when your public IP changed and SSH and the SOCKS tunnel stopped working, or to let another person in.  It makes only AWS API calls, so it works when SSH does not, and it does not start the SOCKS tunnel.

- The command checks every value before it calls AWS.  If one value is not valid, it names each bad value and its reason, changes nothing, and exits non-zero.  A value with host bits set, such as `198.51.100.7/24`, is not valid; the error names the network form, `198.51.100.0/24`.
- Values that are the same CIDR, such as `203.0.113.7` and `203.0.113.7/32`, count as one.
- A rule that already exists is reported and left as it is.
- If AWS refuses one rule, for example because the security group has too many rules, the command still adds the others, reports AWS's reason, and exits non-zero.
- If the public IP cannot be detected, the command tells you to give it with `--cidr`.  Detection asks `checkip.amazonaws.com` first and falls back to `api.ipify.org` when that fails or does not answer with an IPv4 address.  Each waits up to 5 seconds to connect and up to 10 seconds for its answer.

A security group allows a connection that is already open.  After a change, an SSH session or tunnel that is still connected can keep working until it reconnects.

### ingress revoke

Remove the SSH rule (tcp, port 22) for an IPv4 address or CIDR from the cluster's security group.  It takes the same `--cidr` values as `ingress allow`, and with none it uses this machine's detected public IP.

```bash
easy-db-lab ingress revoke --cidr 203.0.113.7
easy-db-lab ingress revoke --cidr 0.0.0.0/0                 # the open rule of an init --open cluster
```

It removes only the exact SSH rule for each CIDR.  Every other rule stays: SSH rules for other CIDRs, the rules for traffic within the VPC, and egress.  It asks for no confirmation, even when the CIDR is your own public IP.

If a CIDR has no SSH rule, the command names it and exits non-zero, but it still removes the rules that do exist.

### hosts

List all hosts in the cluster.

```bash
easy-db-lab hosts
```

### status

Display full environment status.

```bash
easy-db-lab status
```

The `=== KITS ===` section lists every installed kit, marking the running ones with `✓`. Under each running kit it prints the endpoints that the kit's `kit.yaml` declares: the NodePorts on each host of the endpoint's node type. A stopped kit shows no endpoints.  If a running kit's `kit.yaml` cannot be read, the kit shows `(endpoints unavailable: cannot read kit.yaml)` instead of its endpoints.

`status` is the one command that degrades instead of failing outright when the SOCKS proxy
tunnel can't be established. It still reports EC2, VPC, security groups, Spark/EMR, OpenSearch,
S3, kits, observability URLs, and database versions — the last read directly over SSH, which
never uses the tunnel. Only the section that requires the private Kubernetes API (stress jobs)
is marked unavailable, stating the proxy failure as the reason. `status` still
exits non-zero when degraded, so a partial report is never mistaken for a healthy cluster by a
script. See [Network Connectivity](../user-guide/network-connectivity.md) for how to diagnose a
tunnel that won't come up.

### On a managed destination

On a destination whose cluster the provider runs, such as [AWS EKS](../user-guide/eks-target.md),
`init`, `up`, `down` and `status` work as follows. easy-db-lab makes no VMs there, runs no SSH and
installs no K3s, and it reaches the cluster API directly, with no SOCKS tunnel.

- `init` records the cluster and the `direct` network mode. Nothing is made until `up`.
- `up` makes the cluster and writes the workspace `kubeconfig` (mode 0600). The kubeconfig
  authenticates as the service account `easy-db-lab-admin` in `kube-system`, which is bound to
  `cluster-admin`. `up` returns once every node is `Ready`.
- `down` asks before it removes anything, unless you pass `--auto-approve`. It deletes the
  kubeconfig only when nothing remains. If something remains, it keeps the kubeconfig and the
  record, names what remains, and exits non-zero. Run `down` again to finish.
- `status` prints the provider's sections, then each node's name, readiness, instance type and
  zone. Before `up` it prints `no kubeconfig yet` in place of the node list.

These options are refused, because they work only on a destination whose nodes are VMs. The
command names each refused option, changes nothing and exits non-zero:

| Command | Refused options |
|---------|-----------------|
| `init` | `--app` / `--app.count` above 0, `--app.instance-type`, `--vpc`, `--ami`, `--cidr`, `--cni`, the `--ebs.*` options, `--spark.enable`, `--opensearch.enable`, `--no-tailscale`; and, until the observability stack runs there, `--tenant` and the `--redirect-*` options |
| `down` | `--all`, `--packer`, a VPC id |

`init --clean` is refused while `state.json` records the cluster's infrastructure, because deleting
the record would leave the cluster running with nothing to tear it down. Run `down` first.

---

## Cassandra Commands

All Cassandra commands are available under the `cassandra` subcommand group.

### cassandra use

Switch the active Cassandra version, installing it on every targeted node that does not have it.

```bash
easy-db-lab cassandra use <version> [options]
```

| Option | Description | Default |
|--------|-------------|---------|
| `--java`, `-j` | JDK to run the version on: 8, 11, 17, 21 or 25 | the recorded JDK, else the highest supported JDK |
| `--python` | Python version cqlsh runs under | the profile build's, else `3.11.9` |
| `--hosts` | Filter to specific hosts | all Cassandra nodes |

The version can be any name a version source has: a profile build, an ASF release (`4.1.7`) or
release line (`5.0`), a cassandra-builds nightly (`5.0-HEAD`), or a build published by
`cassandra build`. Run `cassandra list` to see them. A name no source has fails before any node
changes. `use` prints the hosts that download the version. A `--java` the version does not support
fails before any node changes and lists the supported JDKs. See
[Versions](../user-guide/installing-cassandra.md#versions) for the source order and the JDK rules.

The cluster state records the active version and its JDK for each node, and every version
installed there.

`use` has two side effects beyond switching the version:

- **It re-applies `cassandra.patch.yaml` to every targeted host as its last step.** Any per-host
  settings you applied earlier with `update-config` are overwritten. Run `cassandra use` first and
  `cassandra update-config --hosts ...` after it, never the other way round. `use` prints the hosts
  it is about to re-apply the file to.
- **It switches the JDK.** The CLI picks the JDK for the version; `--java` overrides it, and the
  JDK you pass is kept for later `use` and `start` runs.

### cassandra build

Build a Cassandra branch checkout on your own machine and publish it to the profile's S3 bucket,
where `cassandra install` can find it by name.

```bash
easy-db-lab cassandra build [<dir>] --java <N> [options]
```

| Option | Description | Default |
|--------|-------------|---------|
| `<dir>` | Cassandra source checkout to build | current directory |
| `--java`, `-j` | JDK major version to build with. Required — it forms part of the build's name | — |
| `--jira` | Ticket this build is for, e.g. `CASSANDRA-19000` | none |
| `--name` | Label folded into the name, to tell your builds apart at a glance | none |
| `--ant-flags` | Extra flags passed to ant | none |

The build runs `ant realclean` then `ant artifacts` in the checkout, under the JDK you name.
`JAVA_HOME` is set for ant only — your shell's default JDK is untouched.

The version comes from the `base.version` property in the checkout's `build.xml`. Nothing is ever
inferred from the branch name — not the version, not the ticket. A branch naming convention is a
habit, not a contract, and this name is permanent once published, so `--jira` and `--name` are the
only ways anything gets into it. The result is named for what identifies it:

```
5.1-CASSANDRA-19000-flushfix-20260905-a1b2c3d-jdk17
<version>-<JIRA>------<--name>--<date>--<sha>--<jdk>
```

The ticket and `--name` segments are dropped entirely when absent, giving
`5.1-20260905-a1b2c3d-jdk17`. `--name` is for the case the rest of the name cannot help with: two
builds of the same commit that differ in something only you know. It sits after the ticket so the
version stays the leading segment and a bucket listing still sorts by release. Letters, digits,
`.`, `_` and `-` only, 40 characters or fewer — anything else is refused rather than quietly
rewritten, because this name is the build's identity in S3 and on every node.
That name is the build's S3 directory, the directory it installs into on a node, and the name
`cassandra install` takes.

A checkout with uncommitted changes builds normally — that is the case this command exists for —
but you are warned, because the sha then does not fully describe what was built, and the manifest
records the tree as dirty.

No cluster is needed. Builds belong to the profile, so one made on your desktop installs from your
laptop.

**Published layout**, under the profile's account bucket:

```
cassandra-builds/5.1-CASSANDRA-19000-20260905-a1b2c3d-jdk17/
    apache-cassandra-5.1-CASSANDRA-19000-20260905-a1b2c3d-jdk17-bin.tar.gz
    manifest.json
```

`manifest.json` records the base version, the full and short sha, the branch and remote, whether
the tree was dirty, the ticket, the ant flags, the supported JDKs (from `java.supported` in the
checkout's `build.xml`), when it was built and by which profile, and the
tarball's size and SHA-256.

Then install it on a cluster:

```bash
easy-db-lab cassandra install 5.1-CASSANDRA-19000-20260905-a1b2c3d-jdk17
```

Nodes fetch the tarball straight from the bucket with their instance profile.

### cassandra install

Install a Cassandra version onto a running cluster without switching to it.

```bash
easy-db-lab cassandra install <version> [options]
```

| Option | Description | Default |
|--------|-------------|---------|
| `--url` | Tarball URL (`.tar.gz` or `s3://`) or git repository URL (with `--branch`) | from the version source |
| `--branch` | Git branch to clone and build, requires `--url` | from the version source |
| `--java`, `-j` | JDK to build and run this version with | the highest supported JDK |
| `--python` | Python version cqlsh runs under | the profile build's, else `3.11.9` |
| `--ant-flags` | Extra flags passed to ant when building from a branch | the release line's flags for the JDK |
| `--reinstall` | Download or build the version again, replacing the install | off |
| `--hosts` | Filter to specific hosts | all Cassandra nodes |

A version name needs no options: it resolves through the same sources as
[`cassandra use`](#cassandra-use). `--url` (with `--branch` for a git build) installs a one-off
build under the name you give. Every targeted node is attempted regardless of what happens on the
others, and each node's outcome is reported individually.

A version already installed on a node is not rebuilt without `--reinstall`:

- Asking for the parameters it was built with is a no-op.
- Asking for different `--java`, `--python`, or `--ant-flags` changes nothing on that node, reports
  which fields disagree, and exits non-zero. To run the existing build under a different JDK, use
  `cassandra use <version> --java <N>` instead.

`--reinstall` downloads or builds the version again, for example to get a new nightly of
`5.0-HEAD`. It re-applies `cassandra.patch.yaml` to the new install. A node where Cassandra runs the
version is refused; stop Cassandra first. A node whose download or build fails keeps its old
install.

A failure on any node also exits non-zero, with the reason reported against that node. A token
embedded in `--url` is used for the download or clone but never written to the cluster state and
never appears in logs, errors, or events.

See [Configuring Cassandra](../user-guide/installing-cassandra.md#custom-builds) for the full
workflow.

### cassandra write-config

Generate a new configuration patch file.

```bash
easy-db-lab cassandra write-config [filename] [options]
```

**Aliases:** `wc`

| Option | Description | Default |
|--------|-------------|---------|
| `-t`, `--tokens` | Number of tokens | 4 |

With no `filename`, the patch is written to `cassandra.patch.yaml` in the workspace. A `filename` you
type is used as typed: a relative one resolves against the directory you run the command from.

### cassandra update-config

Apply configuration patch to all nodes.

```bash
easy-db-lab cassandra update-config [file] [options]
```

**Aliases:** `uc`

With no `file`, the patch is read from `cassandra.patch.yaml` in the workspace. A `file` you type is
used as typed, and is uploaded to each node as `cassandra.patch.yaml`. Each host's version conf
directory (for example `5.0/`) is read from the workspace.

| Option | Description |
|--------|-------------|
| `--restart`, `-r` | Restart Cassandra after applying |
| `--hosts` | Filter to specific hosts |

### cassandra download-config

Download configuration files from nodes.

```bash
easy-db-lab cassandra download-config [options]
```

**Aliases:** `dc`

| Option | Description |
|--------|-------------|
| `--version` | Version to download config for (default: the current one) |
| `--hosts` | Download from these hosts; blank means every host. A host name that matches no node is an error |

Each targeted host's own version is resolved on that host, and one directory is downloaded for each
distinct version among them, so a cluster running a custom build on one node gets a directory for
that build as well as for the stock version. `update-config` needs the directory of each host's
version and, when it is missing, stops before changing the host and names this command.

The files land in a directory named for the version (for example `5.0/`) in the workspace. An
existing directory is never overwritten: the command reports that it already exists and skips the
download. Delete the directory to download it again.

### cassandra start

Start Cassandra on all nodes.

```bash
easy-db-lab cassandra start [options]
```

| Option | Description | Default |
|--------|-------------|---------|
| `--sleep` | Time between starts in seconds | 120 |
| `--hosts` | Filter to specific hosts | - |
| `--sidecar-image` | Container image for the sidecar DaemonSet | `ghcr.io/apache/cassandra-sidecar:latest` |
| `--skip-axonops` | Start Cassandra with no AxonOps agent this time, and do not start `axon-agent` | off |

`start` refuses a targeted node that has no active version; run `cassandra use` first. With AxonOps
on, it installs on each node the AxonOps agent for the node's release and JDK before it starts
Cassandra anywhere. When AxonOps ships no agent for a node's release and JDK, `start` fails before
Cassandra starts on any node, lists the agents AxonOps ships, and names `--skip-axonops`.

Use `--sidecar-image` to test a fork or specific version:

```bash
easy-db-lab cassandra start --sidecar-image ghcr.io/myfork/cassandra-sidecar:my-branch
```

An image in your account's ECR (`<account>.dkr.ecr.<region>.amazonaws.com/<repo>:<tag>`) works the same way. Every node runs the kubelet ECR credential provider from the base AMI, so the node pulls the image with its instance role. easy-db-lab creates no image pull secret, and the pull keeps working on a cluster that runs for days. If a node was launched from a base AMI without the credential provider, `up` fails before K3s starts and names the node and the missing files. Rebuild the images with `easy-db-lab build-image`, then run `down` and `up`.

### cassandra stop

Stop Cassandra on all nodes.

```bash
easy-db-lab cassandra stop [options]
```

| Option | Description |
|--------|-------------|
| `--hosts` | Filter to specific hosts |

### cassandra restart

Restart Cassandra on all nodes.

```bash
easy-db-lab cassandra restart [options]
```

| Option | Description |
|--------|-------------|
| `--hosts` | Filter to specific hosts |

### cassandra nt

Run `nodetool` on database nodes. Each line of output is tagged with its host.

```bash
easy-db-lab cassandra nt status
easy-db-lab cassandra nt --hosts db0,db2 info
```

```
[db0] Datacenter: us-west-2
[db0] ...
```

| Option | Description |
|--------|-------------|
| `--hosts` | Filter to specific hosts |

### cassandra list

List the Cassandra versions you can install, and the ones on each node.

```bash
easy-db-lab cassandra list [--refresh]
```

**Aliases:** `ls`

| Option | Description |
|--------|-------------|
| `--refresh` | Fetch the ASF and cassandra-builds lists again |

No cluster is needed. The table lists, with the `SOURCE` of each: the profile builds (`profile`),
one row per ASF release line with its latest release and its patch releases (`asf`), the
cassandra-builds nightlies (`cassandra-builds`) and the builds published by
[`cassandra build`](#cassandra-build) (`build`).

In a cluster workspace every db node is asked as well, and an `INSTALLED` column shows `all` or the
nodes that have each version. A version installed on a node that no source lists is shown with its
recorded source. A node that cannot be listed is named with its error, and the command exits
non-zero.

The ASF and cassandra-builds lists are cached in the profile directory, so a second run makes no
network call. When a fetch fails and a cache exists, the cached list is shown and marked stale.
When a fetch fails and there is no cache, the command fails and names the URL.

---

## Cassandra Profiling Commands

Runtime async-profiler control under `cassandra profile`. Every command applies to all Cassandra
nodes by default; `--hosts` narrows it to a subset. A cluster profiles CPU automatically from
cluster-up, so these are for changing what is profiled and for pulling profiles out.

This is not the top-level `profile` group, which manages your easy-db-lab user profile. See
[Profile Commands](#profile-commands) for that.

See [Profiling](../user-guide/profiling.md) for the full guide.

### cassandra profile start

Enable profiling with a given set of async-profiler arguments. Arguments after `--` are passed to
`asprof` untouched.

```bash
easy-db-lab cassandra profile start -- -e cpu
easy-db-lab cassandra profile start --loop 30s -- -e wall -i 10ms
easy-db-lab cassandra profile start --hosts db0,db1 -- -e cpu --alloc 512k
```

| Option | Default | Description |
|--------|---------|-------------|
| `--loop` | `15s` | JFR rotation interval |
| `--retention` | `60` | Minutes of profile data to keep on each node |
| `--max-bytes` | `2147483648` | Byte ceiling for each node's profile directory |
| `--hosts` | all | Comma-separated host aliases |

easy-db-lab supplies async-profiler's output file, output format, rotation, and session duration, so
`-f`/`--file`, `-o`/`--output`, bare format words, `--loop`, `-d`/`--duration` and `--timeout` are
rejected at the CLI before any node is contacted. Use `--loop` above to set rotation.

```admonish warning
Never combine a CPU event with wall-clock sampling in one recording. Switch modes with `stop`/`start`
instead — see [the cpu+wall hazard](../user-guide/profiling.md#the-cpuwall-hazard).
```

### cassandra profile stop

Disable profiling. Records an explicit disabled state; the running session is stopped cleanly so its
in-flight chunk is finalized and still ships.

```bash
easy-db-lab cassandra profile stop
easy-db-lab cassandra profile stop --hosts db0
```

### cassandra profile status

Report per node: enabled state, the process being profiled, session age, your arguments verbatim, the
full command line as actually invoked, chunks pending/shipped/rejected, bytes on disk, and the last
shipping error.

```bash
easy-db-lab cassandra profile status
```

### cassandra profile fetch

Download completed JFR chunks into the workspace's `profiles/<host>/`. The chunk currently being written is never
offered — it has no constant pool yet and no tool can read it.

```bash
easy-db-lab cassandra profile fetch
easy-db-lab cassandra profile fetch --last 20 --hosts db0
```

| Option | Default | Description |
|--------|---------|-------------|
| `--last` | `5` | How many of the most recent completed chunks to download |
| `--hosts` | all | Comma-separated host aliases |

### cassandra profile flamegraph

Convert recent chunks into a flame graph on the node and download the result. `jfrconv` arguments
after `--` pass through untouched; its input and output are reserved.

```bash
easy-db-lab cassandra profile flamegraph --last 10
easy-db-lab cassandra profile flamegraph --last 20 -- --threads
```

| Option | Default | Description |
|--------|---------|-------------|
| `--last` | `5` | How many of the most recent completed chunks to convert |
| `--format` | `html` | Output format handed to `jfrconv` |
| `--hosts` | all | Comma-separated host aliases |

`--threads` is the only way to get Cassandra thread-pool attribution: Pyroscope's ingest discards
thread identity.

---

## Cassandra Stress Commands

Stress testing commands under `cassandra stress`.

### cassandra stress start

Start a stress job on Kubernetes.

```bash
easy-db-lab cassandra stress start [options] -- <cassandra-easy-stress arguments>
```

Everything after `--` is passed to `cassandra-easy-stress`, which runs on the cluster; the flags before `--` (`--name`, `--image`, `--tags`) belong to `easy-db-lab`. The `--` is required: `-d` and `--threads` are `cassandra-easy-stress` flags, and without it `easy-db-lab` rejects them as unknown options.

```bash
easy-db-lab cassandra stress start -- KeyValue -d 1h --threads 100
```

**Aliases:** `run`

`--image` runs a custom stress image. An image in your account's ECR (`<account>.dkr.ecr.<region>.amazonaws.com/<repo>:<tag>`) pulls through the kubelet ECR credential provider that every node runs, with the node's instance role. easy-db-lab creates no image pull secret. If the image cannot be pulled, `stress start` fails at once and names the pod, the image and the registry's message.

### cassandra stress stop

Stop and delete stress jobs.

```bash
easy-db-lab cassandra stress stop [options]
```

### cassandra stress status

Check status of stress jobs.

```bash
easy-db-lab cassandra stress status
```

### cassandra stress logs

View logs from stress jobs.

```bash
easy-db-lab cassandra stress logs [options]
```

Each pod's status and log lines are printed tagged with the pod name, for example `[stress-kv-1716-abcde] status Running`. A pod with no logs yet prints `[<pod>] (no logs available yet)`.

### cassandra stress list

List available workloads.

```bash
easy-db-lab cassandra stress list
```

### cassandra stress fields

List available field generators.

```bash
easy-db-lab cassandra stress fields
```

### cassandra stress info

Show information about a workload.

```bash
easy-db-lab cassandra stress info <workload>
```

---

## Utility Commands

### exec

Execute commands on remote hosts via `systemd-run`. Tool output is captured by the systemd journal and shipped to Loki through Fluent Bit and the OTel collector, with accurate timestamps for cross-service log correlation.

#### exec run

Run a command on remote hosts (foreground by default). The command runs through `bash -c`: pass a whole command line as one quoted argument, or pass words after `--`, which are quoted one by one. If the command fails on any host, `exec run` prints that host's output, reports the host, and exits non-zero.

In the foreground, each line of the unit's output is printed tagged with its host, `[db0] ...`, so the output of a parallel run (`-p`) stays readable. A host whose command printed nothing shows `[db0] no output`. Ctrl-C on a foreground run stops the unit on every host it is still running on, so the command does not keep running on the node.

```bash
# Foreground (blocks until complete, shows output)
easy-db-lab exec run -t db -- ls /mnt/db1

# A shell command line, quoted as one argument
easy-db-lab exec run --hosts db0 "df -h /mnt/db1 | tail -1"

# Background (returns immediately, tool keeps running)
easy-db-lab exec run --bg -t db -- inotifywait -m /mnt/db1/data

# Background with custom name
easy-db-lab exec run --bg --name watch-imports -t db -- inotifywait -m /mnt/db1/data
```

| Option | Description |
|--------|-------------|
| `-t, --type` | Server type: db, stress, control (default: db) |
| `--bg` | Run in background (returns immediately) |
| `--name` | Name for the systemd unit, `edl-exec-<name>` (default: the command's first word and a timestamp). Characters systemd does not allow become `-`. |
| `--hosts` | Filter to specific hosts |
| `-p` | Execute in parallel across hosts |

#### exec list

List running background tools on remote hosts.

```bash
easy-db-lab exec list
easy-db-lab exec list -t db
```

#### exec stop

Stop a named background tool.

```bash
easy-db-lab exec stop watch-imports
easy-db-lab exec stop watch-imports -t db
```

### help

Show task-oriented help topics packaged with the tool. These are short guides to common
operations, not a listing of command-line flags.

Run with no argument to list every topic and its description:

```bash
easy-db-lab help
```

Run with a topic name to print that topic's guide. Matching is case-insensitive:

```bash
easy-db-lab help provisioning
```

The seed topics are `provisioning`, `kits`, `stress-testing`, `profiles`, `connecting`, `querying`,
`observability`, `spark`, `cassandra`, and `cassandra-builds`. The `cassandra` topic covers database
lifecycle, version selection, and configuration on a running cluster. The `cassandra-builds` topic
shows how to build a local Cassandra source tree and run it on a cluster. Topics are packaged
markdown files, so `help` works from a Homebrew install with no source checkout. An unknown topic
prints an error that names the bad topic, lists the valid ones, and exits non-zero.

The standard `-h`/`--help` output points here too: the root usage carries a footer directing you to
`help`, and each subcommand that maps to a topic names the related `help <topic>`.

### ip

Get IP address for a host by alias.

```bash
easy-db-lab ip <alias>
```

### version

Display the easy-db-lab version.

```bash
easy-db-lab version
```

### repl

Start interactive REPL.

```bash
easy-db-lab repl
```

Type any command without the `easy-db-lab` prefix. TAB completes commands, subcommands and options; Alt+S toggles the command description under the input line. `help` lists the commands, `cls` (or `clear`) clears the screen, and `exit`, `quit` or Ctrl-D leaves the REPL. History is kept in the profile directory. A line is passed to the command as typed: the REPL does not expand `$VAR`, `~` or `!` history events such as `!!`, does not read a leading `NAME=value` as a variable, and does not treat `|`, `&&`, `;`, `>` or `&` as operators, so a remote command such as `exec run "ps aux | grep java"` reaches the node unchanged. Ctrl-C stops the running command, remote processes included, prints `Interrupted`, and returns to the prompt.

### server

Start the REST status server: cluster status at `/status` and `/stress/status`, API docs at `/swagger`.

```bash
easy-db-lab server [--port <port>] [--bind <address>] [--refresh <seconds>] [--auto-shutdown]
```

See [Server](../integrations/server.md) for details.

---

## Metrics Commands

### metrics stream

Publish chosen metrics to Redis every 5 seconds until stopped.  Each value is one `Metrics.Sample` event on the channel that `EASY_DB_LAB_REDIS_URL` names; the terminal shows one summary line per cycle.

```bash
export EASY_DB_LAB_REDIS_URL=redis://localhost:6379/easydblab-events
easy-db-lab metrics stream [--metrics <name>,<name>,...]
```

| Option | Description | Default |
|--------|-------------|---------|
| `--metrics` | Comma-separated metric names (see `metrics list`) | The 11 default names |

The command needs `EASY_DB_LAB_REDIS_URL` and a running cluster.  It refuses a cluster whose telemetry is redirected to an external stack.  The first Ctrl-C or SIGTERM stops it with exit status 0.  See [Metrics Stream](../integrations/metrics-stream.md).

### metrics list

Print every name `metrics stream` accepts, one per line.  It needs no cluster.

```bash
easy-db-lab metrics list
```

---

## Logs Commands

### logs query

Read the cluster's logs from Loki.

```bash
easy-db-lab logs query [options]
```

| Option | Description | Default |
|--------|-------------|---------|
| `--source`, `-s` | Log source: `cassandra` (application logs, selects `service_name="cassandra"`), `cassandra-gc` (JVM GC log), `journald`, `system`, `tool-runner`, `emr` | All sources |
| `--host`, `-H` | Hostname (`db0`, `app0`, `control0`) | All hosts |
| `--unit` | systemd unit | All units |
| `--since` | Time range (`1h`, `30m`, `1d`); not with `--start` | `1h` |
| `--start` | Window start, a time point (see [Tracing Commands](#tracing-commands)) | None |
| `--end` | Window end, a time point | now |
| `--limit`, `-n` | Most lines to return | 100 |
| `--grep`, `-g` | Only lines containing this text | None |
| `--query`, `-q` | Raw LogQL query, sent unchanged | None |

Every option but `--query` is scoped to this cluster; a raw query reads every cluster in the tenant unless it names a `cluster`. A redirect cluster has no local Loki, so the command refuses there. See [Logs (Loki)](../user-guide/loki.md).

Metrics and logs are no longer snapshotted: Mimir and Loki write to S3 themselves, and `down` flushes them. The `metrics backup`, `metrics import`, `metrics ls`, `logs backup`, `logs import` and `logs ls` commands are gone.

## Tracing Commands

### tracing search

Search this cluster's traces in Tempo.

```bash
easy-db-lab tracing search [options]
```

| Option | Description | Default |
|--------|-------------|---------|
| `--service`, `-s` | Service name (required without `--query`) | None |
| `--operation` | Span operation name | Any |
| `--min-duration` | Trace duration at least this (`500ms`, `1h30m`; units `ms`, `s`, `m`, `h`, `d`, `w`) | None |
| `--max-duration` | Trace duration at most this | None |
| `--errors` | Only traces that hold an error span anywhere | Off |
| `--attr k=v` | Span attribute equals value; repeatable. An integer, a decimal, `true` or `false` is sent unquoted, anything else as a string | None |
| `--host` | `host.name` of a span | Any |
| `--limit`, `-n` | Most traces to return | 20 |
| `--sort` | `recent`: the newest matching traces; `duration`: the slowest (see below) | `recent` |
| `--query`, `-q` | Raw TraceQL, sent unchanged; reads every cluster in the tenant unless it names `resource.cluster`. Refused with any filter option. HOSTS shows `-` unless the query selects the host: end it with `\| select(resource.host.name)` | None |
| `--json` | Print the `tracing.search.v1` JSON | Off |
| `--since` | Window length; not with `--start` | `1h` |
| `--start` | Window start, a time point | None |
| `--end` | Window end, a time point | now |

A time point is `now`; `+<duration>` or `-<duration>` from now (`-90m`, `+1h30m`); an ISO-8601 instant or offset time; a local date-time, read in the machine's zone; a time of day `HH:mm[:ss]`, today in the machine's zone; or epoch milliseconds (13 digits or more). Fewer digits, such as `0930`, are refused. A local time in a daylight-saving gap is refused; one that occurs twice takes the earlier offset. With no option the window is the last hour. `--since D` is `[now-D, now]`, `--start S` is `[S, end or now]`, and `--end E` alone is `[E-1h, E]` (`[E-D, E]` with `--since D`). `--since` with `--start` is refused, and so is a start that is not before its end.

The hosts column shows the hosts of up to 3 matched spans. With `--errors` it can show other services' hosts. With `--query` it shows `-` unless the query ends with `| select(resource.host.name)`, because only a selected attribute comes back with the spans. Tempo reports a trace's duration in whole milliseconds and leaves it out below 1 ms, so such a trace prints `<1ms`. A trace becomes searchable a second or two after it arrives. A window that starts now or later finds nothing.

`--sort duration` searches above a duration floor read from the span-duration buckets, filtered by `--operation` and `--host` and never above `--max-duration`, in at most 3 searches; the last has no floor. The footer says what happened: `slowest 20 of 143 traces >= 800ms`, `slowest 20 of a sample of 500 traces >= 800ms`, `slowest 3 of 3; no floor`, `slowest 20 of a sample of 500 traces; no floor`, `stopped at the 130s search deadline after 2 searches at >= 800ms`, and with `--query`, `slowest 20 of a sample of 500; no floor with --query`. `--limit` above 500 fails. A window shorter than 1m reads its floors from the minute before its end, because span metrics arrive every 15s. `--json` prints only the `tracing.search.v1` object: the footer and the empty-search hint are text output only.

An empty search prints `No traces matched between <start> and <end>.` and then the services that sent spans in the window. When none did, it says so, and that Cassandra and a managed OpenSearch domain send none today: spans come from the stress job's driver and from kits that send OTLP. It exits 0. If the service list cannot be read, it prints the no-traces line, then `service list unavailable: Mimir <status>`, and exits non-zero.

A backend failure exits non-zero. A redirect cluster has no local Tempo, so the command refuses there. See [Tracing from the CLI](../user-guide/monitoring.md#tracing-from-the-cli).

#### JSON schema `tracing.search.v1`

```json
{
  "schema": "tracing.search.v1",
  "window": { "start": "2026-12-19T17:00:00Z", "end": "2026-12-19T18:00:00Z" },
  "traces": [
    {
      "traceId": "00000000000000000000000000abcdef",
      "start": "2026-12-19T17:04:05Z",
      "rootService": "cassandra-easy-stress",
      "rootOperation": "read",
      "durationMs": 12.5,
      "spanCount": 4,
      "errorSpanCount": 0,
      "hosts": ["app0"],
      "moreHosts": false
    }
  ],
  "inspectedBytes": 1048576
}
```

Every field is always present and is `null` when unknown (`rootService`, `rootOperation`, `spanCount`, `errorSpanCount` and `inspectedBytes`). Times are ISO-8601 UTC. `traceId` is 32 lowercase hex digits. `moreHosts` is true when Tempo matched more spans than it returned. `durationMs` is `0` for a trace under 1 ms. A changed field is a new schema version.

### tracing services

List the services that sent spans in a window, with their busiest operations.

```bash
easy-db-lab tracing services [options]
```

| Option | Description | Default |
|--------|-------------|---------|
| `--limit`, `-n` | Most services to list | 20 |
| `--json` | Print the `tracing.services.v1` JSON, with every operation | Off |
| `--since` | Window length (at least `1m`); not with `--start` | `1h` |
| `--start` | Window start, a time point | None |
| `--end` | Window end, a time point | now |

Each service shows its span count and its ten busiest operations, then `+N more`. Services and operations are listed busiest first. Counts are spans sent, rounded to whole numbers; a producer may sample its traces (the stress job sends 1% of requests). The counts come from Mimir, not Tempo. See [Tracing from the CLI](../user-guide/monitoring.md#tracing-from-the-cli).

#### JSON schema `tracing.services.v1`

```json
{
  "schema": "tracing.services.v1",
  "window": { "start": "2026-12-19T17:00:00Z", "end": "2026-12-19T18:00:00Z" },
  "services": [
    {
      "service": "cassandra-easy-stress",
      "spanCount": 1200,
      "operations": [
        { "operation": "read", "spanCount": 800 },
        { "operation": "write", "spanCount": 400 }
      ]
    }
  ]
}
```

Times are ISO-8601 UTC. A changed field is a new schema version.

### tracing aggregate

Compare the latency of a service's operations, hosts or other groups over a window.

```bash
easy-db-lab tracing aggregate --service <service> [options]
```

| Option | Description | Default |
|--------|-------------|---------|
| `--service`, `-s` | Service to aggregate (required) | None |
| `--by` | Group by `operation`, `status`, `method`, `route`, `http-status`, `db-system` or `host` | `operation` |
| `--sort` | Order by `p99`, `rate` or `errors` | `p99` |
| `--limit`, `-n` | Most groups to list, at most 500; above 500 fails | 20 |
| `--json` | Print the `tracing.aggregate.v1` JSON instead of the table; `--limit` applies | Off |
| `--since` | Window length (at least `1m`); not with `--start` | `1h` |
| `--start` | Window start, a time point (see [tracing search](#tracing-search)) | None |
| `--end` | Window end, a time point | now |

Columns are group, count, rate/s, err%, p50, p95, p99, max bucket and exemplar. Percentiles come from the span-duration histogram buckets (2ms to 10s); `>10s` means above the top bucket. The exemplar is the slowest sampled span Mimir holds for the group in the window, not a span of the p99 bucket. The footer prints a ready `tracing get` command for the exemplar of the first row that has one. A window with no span metrics for the service prints `No span metrics for <service> between <start> and <end>.` and the list of services that have some. Groups that hold spans but no finite histogram bucket have no percentile; when every group is like that, the command names them instead, and when only some are, the table's last line names the ones left out (`--json` lists none of them). The counts and percentiles come from Mimir, not Tempo. See [Tracing from the CLI](../user-guide/monitoring.md#tracing-from-the-cli).

#### JSON schema `tracing.aggregate.v1`

```json
{
  "schema": "tracing.aggregate.v1",
  "service": "cassandra-easy-stress",
  "by": "operation",
  "sort": "p99",
  "window": { "start": "2026-12-19T17:00:00Z", "end": "2026-12-19T18:00:00Z" },
  "bucketBoundsMs": [2.0, 4.0, 6.0, 8.0, 10.0, 50.0, 100.0, 200.0, 400.0, 800.0, 1000.0, 1400.0, 2000.0, 5000.0, 10000.0],
  "groups": [
    {
      "key": "read",
      "count": 800,
      "ratePerSecond": 0.222,
      "errorPercent": 0.5,
      "p50": { "ms": 5.0, "aboveMs": null },
      "p95": { "ms": 50.0, "aboveMs": null },
      "p99": { "ms": null, "aboveMs": 10000.0 },
      "maxBucket": { "ms": null, "aboveMs": 10000.0 },
      "exemplarTraceId": "0af7651916cd43dd8448eb211c80319c",
      "exemplarTime": "2026-12-19T17:42:10Z"
    },
    {
      "key": "write",
      "count": 400,
      "ratePerSecond": 0.111,
      "errorPercent": 0.0,
      "p50": { "ms": 4.2, "aboveMs": null },
      "p95": { "ms": 9.5, "aboveMs": null },
      "p99": { "ms": 48.0, "aboveMs": null },
      "maxBucket": { "ms": 50.0, "aboveMs": null },
      "exemplarTraceId": null,
      "exemplarTime": null
    }
  ]
}
```

Every field is always present, `null` when it has no value. Each percentile and `maxBucket` sets exactly one of `ms` and `aboveMs` and the other is `null`; `aboveMs` is the top bucket bound. `bucketBoundsMs` is the connector's finite bucket bounds in milliseconds, read from the data. The `key` of the group of spans with no value for the label is `null` (the table prints `(none)`), so it never matches a real value called `(none)`. A group with no exemplar has `exemplarTraceId` and `exemplarTime` both `null`. `groups` holds at most `--limit` groups, in the `--sort` order. Times are ISO-8601 UTC. A changed field is a new schema version.

### tracing get

Print one trace from Tempo as a span tree.

```bash
easy-db-lab tracing get <trace-id> [options]
```

`<trace-id>` is 1 to 32 hex digits in any case; it is lowercased and padded on the left to 32. Anything else is refused.

| Option | Description | Default |
|--------|-------------|---------|
| `--min-duration` | Hide spans shorter than this, with their children, and say how many (`1ms`; units `ms`, `s`, `m`, `h`, `d`, `w`) | None |
| `--depth` | Cut the tree below this depth (the roots are depth 1) and say how many spans were cut | None |
| `--attributes` | Print each span's attributes under its line, sorted by key | Off |
| `--no-collapse` | Print every span; do not fold siblings with the same service and operation | Off |
| `--critical-path` | Print only the spans that set the trace's end. Turns the fold off | Off |
| `--max-lines` | Most tree lines to print; `0` prints all. A cut tree says how many lines exist | 200 |
| `--json` | Print the `tracing.get.v1` JSON | Off |
| `--since` | Window length; not with `--start` | `1h` |
| `--start` | Window start, a time point (see [tracing search](#tracing-search)) | None |
| `--end` | Window end, a time point | now |

The header shows the trace's start, duration, span count and service count. Each line shows the service, operation, duration, self time (the duration less the union of its children's time), the host and a trailing `!` for an error. Siblings with the same service and operation fold into one `×N` line with their p50, max, summed self time and error count (`!3`); their children merge and fold by the same rule. A root whose parent is not in the trace is marked `(parent not in trace)`. Trims apply in this order: the critical path, the fold, `--min-duration`, `--depth`, then the line cap.

The lookup is by ID across the tenant, within the window. The ID is 1 to 32 hex digits in either case. A trace Tempo holds whose spans all fall outside the window exits non-zero, says the trace exists but has no span in the window, and says to widen it with `--since` or `--start`. A trace Tempo does not hold exits non-zero with "not found" and the same advice. A window that starts now or later is refused before any lookup, naming `--start` and `--end`. A trace of another cluster is marked `(from cluster <name>)`. When Tempo could not combine the whole trace, the header prints Tempo's message. A backend failure exits non-zero. A redirect cluster has no local Tempo, so the command refuses there. See [Tracing from the CLI](../user-guide/monitoring.md#tracing-from-the-cli).

#### JSON schema `tracing.get.v1`

```json
{
  "schema": "tracing.get.v1",
  "traceId": "0af7651916cd43dd8448eb211c80319c",
  "window": { "start": "2026-12-19T17:00:00Z", "end": "2026-12-19T18:00:00Z" },
  "partial": false,
  "cluster": "test-cluster-c1",
  "start": "2026-12-19T17:04:05Z",
  "durationMs": 100.0,
  "spanCount": 3,
  "serviceCount": 2,
  "hidden": { "belowMinDuration": 0, "belowDepth": 0 },
  "roots": [
    {
      "type": "span", "service": "api", "operation": "handle",
      "startOffsetMs": 0.0, "durationMs": 100.0, "count": null, "p50Ms": null, "maxMs": null,
      "selfMs": 70.0, "hosts": ["app0"], "errorCount": 0, "spanId": "00f067aa0ba902b7",
      "parentMissing": false, "attributes": null, "children": []
    }
  ]
}
```

Every field is always present and is `null` when unknown or not meant for that node type. `type` is `span` or `group`: a span has `durationMs` and `spanId`, a group has `count`, `p50Ms` and `maxMs`. `attributes` is an object of the span's own attributes with `--attributes`, else `null`, and always `null` for a group. `cluster` is the cluster the trace's spans name, or `null`. `partial` is true when Tempo could not combine the whole trace. The JSON keeps the fold, `--min-duration`, `--depth` and `--critical-path`, but not the line cap. The top-level fields print one a line, and each root prints as one compact line, so a trace nested thousands deep stays small. Times are ISO-8601 UTC. A changed field is a new schema version.

---

## Profiling Commands

The `profiling` commands read this cluster's profiles from Pyroscope; see [Profiling Commands](profiling-commands.md).

## Kubernetes Commands

### k8 apply

Apply observability stack to K8s cluster.

```bash
easy-db-lab k8 apply
```

### platform cni

Show the pod-network datapath. Read-only.

```bash
easy-db-lab platform cni
```

On a Cilium cluster, prints the routing mode, IPAM mode, kube-proxy replacement, masquerade interfaces, native routing CIDR, and the Hubble UI URL, then one block per node with its ENI count, subnet CIDRs, and IPs allocated, used, and available. The values are read from the `cilium-config` ConfigMap and the `CiliumNode` objects on the control node. On a Flannel cluster, prints one line that names Flannel and exits 0. See [Pod Networking (CNI)](../user-guide/networking.md).

---

## Observability Commands

These commands inspect the [account compactor](../user-guide/compactor.md). They work outside a cluster workspace: the account bucket comes from the profile.

### observability compactor status

Print who holds the compactor's store lease: the holder (the cluster and the pod), the lease's sequence number, when it was last renewed and how long ago. It reads the lease in the account bucket's region and changes nothing. A lease that has not been renewed for longer than its 2-minute TTL is shown as expired. When no compactor has ever taken the lease, it says so.

```bash
easy-db-lab observability compactor status
```

There is no `start` or `stop`: every cluster runs a compactor pod, and the lease decides which one compacts.

## Grafana Commands

### grafana update-config

Build and apply the full observability stack to the K8s cluster, including Grafana and its core dashboards. `up` runs this automatically.

The core dashboards are copied as a file tree onto the control node's Grafana data directory (`/mnt/db1/grafana/dashboards`), one subdirectory per Grafana folder. Grafana's file provider re-reads that directory every 10 seconds and files each dashboard into a folder named after its subdirectory. The command reads the tree from the installed build, so run `./gradlew installDist` after editing a dashboard before running it from a source checkout.

```bash
easy-db-lab grafana update-config
```

### grafana install

Upload a single dashboard JSON file to the running Grafana instance through its HTTP API. This is the one-off path for a dashboard that is not part of the core tree; it does not touch the copied tree, and the dashboard is updated in place only if the JSON carries a top-level `uid`. Before the upload, the command applies the same defaults `up` applies, from the workspace's cluster state: each tenant picker selects the cluster's own tenant, and `cluster`, `baseline_cluster` and `candidate_cluster` select the current cluster.

```bash
easy-db-lab grafana install my-dashboard.json --folder=experiments
```

| Option | Description | Default |
|--------|-------------|---------|
| `--folder` | Grafana folder to install into; created if it does not exist | `General` |

### grafana annotate

Create a Grafana annotation on the running cluster. Use it to drop an A/B config-change marker on the dashboards' timeline; for example, before and after a Cassandra setting change.

A plain global marker (no `--dashboard` and no `--panel` scope) is automatically tagged `easydblab`, in addition to any `--tags` you pass. Every annotation is also mirrored to Loki as it is created, and the core dashboards read their markers from Loki, so a global marker renders on every core dashboard and is still readable from S3 after the cluster is gone. A scoped marker (`--dashboard` or `--panel`) is not auto-tagged; it renders on its target dashboard. If Grafana creates the annotation but the mirror to Loki fails, the command reports the created annotation and its id, then exits non-zero; the next `grafana backup` or `down` mirrors it. The command reaches Grafana over the SOCKS proxy. If the Grafana API is unreachable, the command exits non-zero and names the endpoint.

```bash
easy-db-lab grafana annotate --text "raised concurrent_writes to 128" --tags config
```

| Option | Description | Default |
|--------|-------------|---------|
| `--text` | The annotation body text (required) | - |
| `--tags` | Tags to attach; repeat the flag or comma-separate | none |
| `--time` | Start time: `now`, a relative offset like `-30m`/`-2h`/`-1d`, an ISO-8601 instant, or epoch millis | `now` |
| `--time-end` | Optional end time; produces a region annotation (same formats as `--time`) | none |
| `--dashboard` | Optional dashboard UID to scope the annotation to one dashboard | all dashboards |
| `--panel` | Optional panel id to scope the annotation to one panel | all panels |

### grafana backup

Back up the cluster's Grafana annotations to the observability store in the account bucket.

The annotations are the A/B config-change markers worth keeping after the ephemeral cluster is torn down. The artifact lands at `grafana/annotations/<tenant>/<yyyyMMdd-HHmmss>_<name>-<clusterId>.json`, so backups from clusters that share a tenant never overwrite each other. The command reports the resulting S3 URI on success. If no S3 bucket is configured, it fails fast with the standard "run `up` first" message.

Before it writes the file, the command mirrors every annotation to Loki (`source="annotation"`), so the annotations can also be read from Loki's store after the cluster is gone; see [Logs (Loki)](../user-guide/loki.md#annotations). An annotation older than 8760 hours or more than 24 hours ahead is outside the window Loki accepts: it is skipped with a warning naming its id, and it is still in the JSON backup.

The backup captures up to 5000 annotations in one call. If the cluster has 5000 or more, the command fails and backs up nothing, rather than persisting the first 5000 as a complete backup. This makes a truncated backup impossible to mistake for a full one.

```bash
easy-db-lab grafana backup
```

This backup also runs automatically before teardown; see [`down`](#down).

---

## Report Commands

### report upload

Attach markdown documents to the current test. Each file is stored in the test's folder in the account bucket, `reports/<tenant>/<name>-<id>/`, with an HTML copy, and the test's `index.html` is rebuilt to hold every document, each under its own heading, in name order. The Tests and comparison dashboards show that index. A file with the name of a stored document replaces it.

The command accepts only `.md` files whose names hold letters, digits, `.`, `_` and `-`, and refuses `index.md` and a name given twice. It checks every file first; if it refuses any, it names each one and uploads nothing. It uses your own AWS credentials and needs only the workspace's `state.json`, so it works before and after `down`.

If an upload fails, the command names the failed file and each document it already stored.  Those documents are in the bucket but not yet in the index.  Run the command again.

```bash
easy-db-lab report upload results.md notes.md
```

| Argument | Description |
|----------|-------------|
| `FILE...` | One or more markdown files (required) |

Two uploads for one test at the same moment can each rebuild the index without the other's document; the next upload restores it.

---

## ClickHouse Commands

### clickhouse start

Deploy ClickHouse cluster to K8s.

```bash
easy-db-lab clickhouse start [options]
```

### clickhouse stop

Stop and remove ClickHouse cluster.

```bash
easy-db-lab clickhouse stop
```

### clickhouse status

Check ClickHouse cluster status.

```bash
easy-db-lab clickhouse status
```

---

## Spark Commands

### spark submit

Submit Spark job to EMR cluster.

```bash
easy-db-lab spark submit [options]
```

### spark status

Check status of a Spark job (the most recent job, or the one `--step-id` names).

```bash
easy-db-lab spark status [options]
```

| Option | Description |
|--------|-------------|
| `--step-id` | EMR step ID (defaults to the most recent job) |
| `--verbose`, `-v` | Show detailed step information (equivalent to `aws emr describe-step`) |
| `--logs` | Download the step's `stderr.gz` from S3 and print it; if EMR has not uploaded it yet, print the S3 path where it will appear |

### spark jobs

List recent Spark jobs on the cluster.

```bash
easy-db-lab spark jobs
```

### spark logs

Query a Spark job's logs from Loki (the most recent job, or the one `--step-id` names).

```bash
easy-db-lab spark logs [options]
```

| Option | Description | Default |
|--------|-------------|---------|
| `--step-id` | EMR step whose job's logs to show | Most recent job |
| `--limit`, `-n` | Most lines to return | 100 |
| `--since` | Window length; not with `--start` | `1d` |
| `--start` | Window start, a time point (see [Tracing Commands](#tracing-commands)) | None |
| `--end` | Window end, a time point | now |

---

## OpenSearch Commands

### opensearch start

Create an AWS OpenSearch domain.

```bash
easy-db-lab opensearch start [options]
```

### opensearch stop

Delete the OpenSearch domain.

```bash
easy-db-lab opensearch stop
```

### opensearch status

Check OpenSearch domain status.

```bash
easy-db-lab opensearch status
```

---

## AWS Commands

### aws vpcs

List all easy-db-lab VPCs.

```bash
easy-db-lab aws vpcs
```
