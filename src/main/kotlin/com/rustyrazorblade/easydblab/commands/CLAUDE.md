# Commands Package

This package contains all CLI commands for easy-db-lab. Commands are implemented using PicoCLI and serve as a thin orchestration layer between the user and the service layer.

## Architecture Principles

### Commands Are Thin Orchestration Layers

Commands should:
- Parse and validate user input
- Load cluster state and configuration
- Delegate work to services
- Format and display output to the user

Commands should NOT:
- Execute SSH commands directly (use `RemoteOperationsService` or domain services)
- Run helm or kubectl directly (use `HelmService` / `KubectlService`, which go through `ClusterTooling`)
- Make K8s API calls directly (use `K8sService` or `StressJobService`)
- Call AWS/cloud provider APIs directly (use `AccountIdentity`, `IamRoles`, `S3BucketAdmin`, `EC2Service`, etc.)
- Contain business logic (belongs in services)

### Example: Good vs Bad

**Bad - Direct SSH in command:**
```kotlin
class MyCommand : PicoBaseCommand(context) {
    override fun execute() {
        remoteOps.executeRemotely(host, "sudo systemctl start cassandra")
    }
}
```

**Good - Delegating to service:**
```kotlin
class MyCommand : PicoBaseCommand(context) {
    private val cassandraService: CassandraService by inject()

    override fun execute() {
        cassandraService.start(host).getOrThrow()
    }
}
```

## Package Organization

The `PicoCommand` interface itself lives in `kernel/`, not here. `services/CommandExecutor` needs
it, and keeping it in `commands/` made `services` depend on `commands` while `commands` already
depended on `services`. `PicoBaseCommand` stays in this package.

```
commands/
├── CLAUDE.md              # This file
├── PicoBaseCommand.kt     # Base class for all commands
├── cassandra/             # Cassandra-related commands
│   ├── Cassandra.kt       # Parent command group
│   ├── stress/            # Stress testing subcommands
│   │   ├── Stress.kt      # Parent stress command
│   │   ├── StressStart.kt
│   │   ├── StressStop.kt
│   │   ├── StressStatus.kt
│   │   └── StressLogs.kt
│   └── ...
├── aws/                   # AWS-specific commands (e.g., PruneAMIs)
├── clickhouse/            # ClickHouse commands
├── grafana/               # Grafana commands
├── ingress/               # ingress allow, ingress revoke — SSH rules on the cluster's security group; EC2 API calls only, never the SOCKS tunnel (@RequireProfileSetup, no @RequiresProxy)
├── install/               # Kit install internals (BaseInstallCommand, KitInstallCommand, KitRunnerCommand, KitStatusCommand, factories)
├── kit/                   # Kit management commands (kit install, kit list, kit uninstall) + <kit> sql
│   ├── Kit.kt             # Parent command group
│   ├── Install.kt         # kit install — scaffolds kit files (dynamic subcommands added at startup)
│   ├── KitList.kt         # kit list — lists discoverable templates
│   ├── KitSqlCommand.kt   # <kit> sql — runs SQL over the kit's JDBC endpoint; SOCKS-bridged when tunnel-only (#740)
│   └── Uninstall.kt       # kit uninstall — removes an installed kit
├── logs/                  # logs query — reads the cluster's logs from Loki
├── managed/               # init, up, down and status on a provider-managed cluster (EKS): ManagedClusterCommands, VmOnlyOptions (the refused options), ManagedNodeList (the status node list). See "Managed Destinations" below
├── metrics/               # metrics stream — publishes chosen metrics from Mimir to Redis every 5s until stopped (@RequireProfileSetup, @RequiresProxy; the work is services/metrics/MetricsStreamService); metrics list — prints the 14 accepted names with println
├── observability/         # observability compactor status — prints the account compactor's lease; no cluster workspace needed (bucket from the profile), read-only println
├── opensearch/            # OpenSearch commands
├── platform/              # Platform substrate commands (platform create-pvs, platform info, platform cni)
├── profile/               # Profile inspection and setup (profile show, profile setup: the destination picker `SetupProfile`, the shared part `SharedSetupPart` (email; AxonOps and Tailscale when the target `isVm`) and the AWS destination part `AwsProfileSetupFlow`)
├── profiling/             # profiling services — reads the cluster's profiles only through ProfileQueryService (Pyroscope's query API; the adapter is services/profilereads/pyroscope), never from the nodes; architecture/ProfilingReadBoundaryTest holds that rule. Read-only println, `--json` is json/ServicesJson (`profiling.services.v1`); ServiceProfiles folds label sets into rows, ProfilingServicesReport prints them, ProfilingSourcesText is the shared empty answer
├── readout/               # The output pieces the read-out commands (`tracing`, `profiling`) share: TextTable, TerminalText, TimeOfDayText, WindowJson, durationMs and the `readoutJson` encoder
├── report/                # report upload — a test's markdown documents in the account bucket; works after down
├── socks/                 # socks start, socks stop — the workspace SOCKS5 tunnel for tools outside the CLI
├── spark/                 # Spark commands
├── tailscale/             # Tailscale VPN commands
├── tracing/               # tracing search, tracing get (TreeRender, json/GetJson written by an explicit walk) — reads the cluster's traces through TraceQueryService; read-only println, `--json` from the kotlinx data classes in tracing/json/ (`tracing.search.v1`); DurationText, TraceGetHint and TracingFailureText are tracing's own output pieces; `--sort duration` runs `services/tracing/DurationSortSearch` over the floors `DurationFloor` picks from the span-duration buckets, and `SlowestFooter` says how the rows were found; `tracing services` lists the services that sent spans (`ServicesReport` for the text, `json/ServicesJson` for `tracing.services.v1`), read through `SpanMetricsReader`; `tracing aggregate` prints per-group count, rate, error %, bucket percentiles and an exemplar (`AggregateReport` for the rows, sort and text, `json/AggregateJson` for `tracing.aggregate.v1`): it sorts and applies `--limit` first, then reads exemplars for the shown groups only
├── mixins/                # Reusable PicoCLI mixins
├── converters/            # Type converters for PicoCLI
├── formatters/            # Output formatters
└── *.kt                   # Top-level commands (Up, Down, Init, Start, Stop, Server, Repl, Cleanup, etc.)
```

## Creating New Commands

### 1. Extend PicoBaseCommand

```kotlin
@Command(
    name = "my-command",
    description = ["Description for help text"],
)
class MyCommand(
    context: Context,
) : PicoBaseCommand(context) {

    override fun execute() {
        // Implementation
    }
}
```

### 2. Inject Services

```kotlin
class MyCommand(context: Context) : PicoBaseCommand(context) {
    private val myService: MyService by inject()

    override fun execute() {
        myService.doSomething().getOrThrow()
    }
}
```

### 3. Use Annotations

- `@RequireProfileSetup` - Require a set-up profile (see Annotations below)
- `@RequireSSHKey` - Require SSH key to be available

### 4. Register in CommandLineParser

Add to `CommandLineParser.kt`:
```kotlin
commandLine.addSubcommand("my-command", MyCommand(context))
```

For nested commands:
```kotlin
val parentCommand = CommandLine(Parent())
parentCommand.addSubcommand("child", ChildCommand(context))
commandLine.addSubcommand("parent", parentCommand)
```

## Dynamic Subcommands (install and kit runner)

Two groups of subcommands are registered dynamically at startup by `CommandLineParser` — do **not**
hand-code Kotlin classes for these:

### kit install &lt;kit&gt; subcommands

`registerDynamicInstallSubcommands()` scans all available `kit.yaml` files (classpath + profile
dir) and registers a `kit install <kit>` subcommand for each via `KitInstallCommandFactory`.
Flags, defaults, and collision detection are declared in `kit.yaml` — no Kotlin needed.
A kit whose `kit.yaml` cannot be loaded (invalid YAML, a duplicate option) is skipped with an `Event.Kit.LoadFailed` warning that names the kit and the file, so one bad kit source never stops the CLI; `kit source list` and `kit source remove` keep working and can remove it.

To add a new installable kit: create `src/main/resources/.../kits/<name>/kit.yaml` and
template files (including `bin/start.sh.template`, `bin/stop.sh.template`). No code changes needed.

### &lt;kit&gt; start/stop subcommands

`registerDynamicKitSubcommands()` registers the kit directories reported by
`WorkspaceKitScanner` (`services/`). A working-directory subdirectory qualifies only when it
contains a `kit.yaml`; a `bin/` directory alone does not, because Cassandra checkouts and
virtualenvs have one too. Each qualifying directory becomes a top-level subcommand group
(`easy-db-lab clickhouse`); each script in its `bin/` becomes a subcommand
(`easy-db-lab clickhouse start`).

`WorkspaceKitScanner` is the single source of truth for that rule, and the `=== KITS ===` section
of `status` reads the same service, so both apply one discovery rule. Registration drops a
discovered kit after the scan when its name collides with a core command, or when
`buildKitGroup` throws, so `status` may list a kit that has no subcommand. A `kit.yaml` that does not parse or fails validation makes `buildKitGroup` throw a `ConfigurationException` naming the kit, the file and the problem; registration then emits `Event.Kit.LoadFailed` (kit, file, reason) and every other command still runs. The same holds for an installable kit (profile, kit source or built-in): `InstallTemplateResolver.loadInstallConfig` throws the `ConfigurationException`, `registerDynamicInstallSubcommands` emits `Kit.LoadFailed` and registers no `kit install <kit>`, and `kit list` shows the kit as `invalid:` with the file and the cause.

Scripts are run by `KitRunnerCommand`, a thin command over `services/kit/KitPhaseWorkflow`, with cluster state variables injected as environment
variables. Dashboard JSON files in `<kit>/dashboards/` are installed into Grafana
automatically after a successful `start`.

If a kit dashboard does not reach Grafana, `start` fails (exits non-zero) for every kit, and the kit's pods keep running. A missing declared dashboard file, or a dashboard Grafana rejects, emits `Event.Grafana.KitDashboardInstallFailed` (kit, dashboard, reason). A tenant listing or dashboard files that cannot be read or rendered emit `Event.Grafana.KitDashboardsSkipped` (kit, dashboards, reason). A failed metrics registration likewise emits `Event.Kit.MetricsRegistrationFailed` and fails `start`.

## Annotations

- `@RequireProfileSetup` — require a set-up profile before execution: `ProfileStore.isSetup()`, true when `profile.yaml` exists or an earlier release's `settings.yaml` holds credentials (the first load converts it). Otherwise the executor's `ProfileSetupGate` runs `profile setup`, asks the user to rerun the command, and exits. Read profile values at use through `ProfileAccess` / `AwsDestinationAccess`, never a Koin-bound snapshot.
- `@RequireSSHKey` — require SSH key to be available
- `@RequireDocker` — require a Docker daemon to be reachable before execution
- `@RequiresProxy` — command's execution path reaches the private K8s API (Fabric8, via
  `K8sClientProvider`) or a private cluster HTTP endpoint (via `ProxiedHttpClientFactory`), and
  therefore needs the SOCKS5 tunnel. The executor's `ProxyGate` starts the
  tunnel before the command runs, when the cluster is provisioned, infrastructure is UP, and
  the cluster's network mode is `socks`; a failure to establish it propagates and aborts the command. See
  `annotations/RequiresProxy.kt` and design decision D7/D9 in
  `openspec/changes/up-fail-fast/design.md`.

  Commands driving remote tooling over SSH — helm and kubectl through `ClusterTooling`
  (`SshClusterTooling`), cilium through `RemoteOperationsService` — run *on the control node*
  and do **not** need this annotation. There is no local client making the call, and SSH never
  traverses the SOCKS tunnel (the tunnel exists only to reach the private Kubernetes API from the
  developer's machine). `Down` is a concrete example: its first
  actions unpublish the proxy port and stop the `edl-socks-tunnel` process and its ssh, so it must not carry `@RequiresProxy`
  or it would start a tunnel it exists to tear down.

  The annotation takes one parameter, `tolerateFailure: Boolean = false`. When `true`, a proxy
  failure is recorded on `ProxyPreflight` (`recordFailure`) instead of aborting the command, which must then
  query that holder (`failure()`) itself to render a degraded result. `Status` is the only command that sets
  this — it is read-only, so reporting a partial view can never leave the cluster in an
  unexpected state, and it is the command a user reaches for when the cluster is already broken.
  **No state-mutating command may set `tolerateFailure = true`.**

  There is deliberately no test enforcing that this annotation is applied to every command that
  reaches the private cluster network. Any such test would have to hand-maintain either a list of
  proxy-reaching service types or a suppression list for bytecode-reachability false positives —
  both are lists masquerading as checks that pass while silently covering less as the codebase
  moves. This is safe specifically because the annotation is opt-in (D7): a missed annotation
  degrades to a confusing Fabric8/HTTP connection error, the same failure mode the codebase had
  before the annotation existed, rather than breaking a previously-working command. Apply it by
  reading the command's execution path, not by a mechanical check.
- `@TriggerBackup` — trigger a cluster state backup after execution
- `@PreExecute` / `@PostExecute` — lifecycle hooks around command execution

## Managed Destinations

A target whose cluster the provider runs (EKS) binds the lifecycle ports (`services/lifecycle`: `ClusterProvisioning`, `ClusterTeardown`, `StatusSections`) in its command module, `TargetPlugin.module(target)`.

- After the `@RequireProfileSetup` gate, the executor's `TargetModulesGate` loads the active profile's target module through `services/PluginModuleLoader`, once per Koin graph, with `allowOverride = false`. A module that binds a type the core provides fails the command with `Command.PluginModuleConflict`. A command without `@RequireProfileSetup` loads nothing, and a `@TargetLess` command never reads the workspace's target.
- `Init`, `Up`, `Down` and `Status` each hand off in one line when `ManagedClusterCommands.bound(koin)` returns an instance, which it does only when `ClusterProvisioning` is bound. A VM target binds none, so its path is unchanged.
- `ManagedClusterCommands` does what every managed target shares: it refuses the VM-only options (`VmOnlyOptions`, the one table of them, emitting `Command.OptionsNotAvailable`) and `init --clean` while infrastructure is recorded (`Setup.CleanRefusedRecordedInfrastructure`). It records `NetworkMode.Direct`, writes the workspace kubeconfig through the `ManagedKubeconfig` port (`services/ServiceAccountKubeconfig`), and deletes it only when `down` leaves nothing behind. The target does the provider's part through the ports.
- Tests: `commands/managed/ManagedWorkspace` (test sources) wires the executor with the `FixtureTargetPlugin` "managed" destination and the lifecycle fakes in the `target-api` test fixtures (`services/lifecycle/FixtureLifecycle`). It binds a fake `ManagedKubeconfig`, so no unit test needs a cluster. `ServiceAccountKubeconfigIntegrationTest` covers the real kubeconfig against K3s.

## Special Long-Running Commands

- **`Server`** — starts the REST status server (`server/StatusServer`: `/status`, `/stress/status`, `/swagger`, with the background `StatusCache`). Does not exit until stopped.
- **`Repl`** — starts interactive REPL. Does not exit until user quits. It sets `context.isInteractive = true` to keep resources (like CQL sessions) alive across invocations. It runs on jline 4's `org.jline.shell.Shell`; `ReplCommandGroup` is the picocli bridge, and it runs every line through the root `CommandLine` so the root's execution strategy applies. That strategy is `ReplExecutionStrategy`: it runs the deepest `PicoCommand` through the `CommandExecutor` lifecycle, and ends a line Ctrl-C cancelled (the lifecycle rethrows the `InterruptedException`) by clearing the interrupt flag, printing `Interrupted` and returning the error exit code. A command that is not a `PicoCommand` runs through picocli's `RunLast`, which wraps its exception in an `ExecutionException`; an interrupt there ends the line the same way. The REPL runs every line on one thread, so `CommandExecutor` clears the thread's scheduled commands after each top-level command, and a failed command runs none of them. `ReplShell` builds the shell; it also turns off the line reader's `!` history events (`DISABLE_EVENT_EXPANSION`). `LiteralLineDispatcher` keeps each line literal: it replaces jline 4's line handling (alias and local `$VAR`/`~` expansion, a leading `NAME=value` stored as a variable, a trailing `&` run in the background, and the `|`, `&&`, `;`, `>` operators) and runs the whole line as one command, because a line often carries a remote shell command. Hidden commands are left out of `commands()` (first-word completion and `help`) and still run through `command(name)`. Do not use jline's `jline-picocli` `PicocliCommand`: it executes the subcommand directly and skips that strategy. Both strategies (the CLI's in `CommandLineParser` and `ReplExecutionStrategy`) first run `ParsedLineGate.check`: it prints help or version asked of any level of the line (the root included) and runs nothing, then `DroppedParentOptions.refuse` makes an option given to a command group ahead of one of its subcommands (`kit install --kit x clickhouse`) a usage error, because no subcommand reads its parent's options. The rules are in the `command-line-parsing` spec.
- **`metrics stream`** — runs cycles on the command thread until the first Ctrl-C or SIGTERM, then returns normally (exit 0).

## Available Services

Commands should delegate to these services:

| Service | Purpose |
|---------|---------|
| `CassandraService` | Cassandra lifecycle (start, stop, restart) |
| `WorkloadLifecycle` | The start and stop transition of a workload (a kit, or the database): records it in `runningKits`, then fires the kit hooks |
| `CassandraVersionCheck` | The check `cassandra start` and `restart` run first: every targeted node has a version and JDK recorded |
| `KitPhaseWorkflow` (`services/kit/`) | One kit phase end to end, for `KitRunnerCommand` |
| `SidecarService` | Cassandra sidecar management |
| `K8sService` | Kubernetes operations on the workspace cluster (no host argument; includes the read queries `listJobs`, `listPods`, `listPodsByLabel`, `getNodes`, `isReachable`). Each sub-interface (`K8sManifestOperations`, `K8sJobOperations`, `K8sNamespaceOperations`, `K8sStorageOperations`, `K8sPodOperations`, `K8sReadOperations`) is also registered in Koin; a service that uses only one injects that one |
| `K3sService` | K3s cluster management |
| `StressJobService` | Stress testing jobs on K8s |
| `HostOperationsService` | Parallel operations across hosts (see below) |
| `ClusterProvisioningService` | EC2 instance provisioning |
| `ClusterConfigurationService` | Cluster configuration management |
| `AWSResourceSetupService` | IAM roles, security groups, VPC setup (`services.aws`) |
| `AwsS3BucketService` | S3 bucket admin: creation, request metrics, policies (`services.aws`); never sets lifecycle rules |
| `OpenSearchService` | OpenSearch domain management (`services.aws`) |
| `SshIngressService` | SSH ingress rules on the workspace cluster's security group (`services.aws`), for `ingress allow` / `ingress revoke`: validates every `--cidr` with `network/Ipv4Cidr` before any AWS call (or uses the detected public IP), changes one exact tcp/22 rule per CIDR, and returns a sealed `IngressResult`; it emits no events |
| `GrafanaDeployService` | Grafana deployment: datasources, the dashboard tree, the Grafana K8s resources |
| `GrafanaClient` | The running Grafana's HTTP API: dashboard install, folders, annotations |
| `DocumentService` | A test's documents under `reports/<tenant>/<name>-<id>/` (`services/documents/`), used by `report upload` and `up` |
| `ObservabilityHttp` | The one tenant-aware HTTP path to Mimir and Loki on the control node (SOCKS only in the `socks` network mode) |
| `BackendCall` / `BackendReadFailures` | The one classification of a backend read into `BackendReadException` (timeout, unreachable, error status, unreadable body). Each adapter that reads through `ObservabilityHttp` holds one `BackendCall` (Tempo, and Pyroscope with `detailedFailures`, so every failure names its selector and a refused body its parse reason); only a 200 is a success; a reader that sends through another client classifies its socket failures with `BackendReadFailures` (Mimir span metrics) |
| `MimirQueryService` | PromQL instant queries against Mimir |
| `SpanMetricsReader` (`services/tracing/`) | Span counts and span-duration buckets of this cluster, for `tracing services`, the empty-search hint and `--sort duration`; the per-group histograms (`aggregate`) and slowest exemplars (`exemplars`) for `tracing aggregate`; `MimirSpanMetricsReader` is its adapter over `MimirQueryService`, and refuses a window under a minute |
| `PromQl` / `PromSelector` / `PromMatcher` | Builders for the PromQL this tool writes: quoted label values, selectors, `windowCount` (the counting rule every span-metric read shares) and `sumBy` |
| `LokiQueryService` | LogQL queries against Loki; build them with `LogQl` (scoped to the current cluster) |
| `AnnotationMirror` | Copies Grafana annotations into Loki (`push` one, `syncAll`) |
| `AccountBucketSetup` | The bucket step of `up` (`services.aws`): account and data buckets, the instance role's inline policies (`S3Access` + `SessionManagerInstance`, via `AWSResourceSetupService` and `InstanceRolePolicies`) and the bucket policy |
| `LaunchCapacityPreflight` (`services/aws/`) | The checks `up` runs right after discovery and before its first RunInstances, for the instances still to launch only: zone count, zone offerings, the On-Demand standard vCPU quota, the network interface quota and free subnet addresses (`verifyCapacity`), and once the subnets and security group exist a RunInstances dry run per server type (`verifyLaunchPermitted`). Facts come from `AccountCapacity` (`Ec2AccountCapacity`: EC2 and Service Quotas) |
| `ProvisioningPreflight` | The checks `up` runs before provisioning: a control node, a well-formed telemetry redirect, a connected local Tailscale client on a Tailscale cluster, and the AWS CLI plus Session Manager plugin (`LocalSsmTooling`) when the profile's SSH transport is `ssm` |
| `CompactorLeaseReader` | The account compactor's lease (`services`, built on the `CompactorLeaseSource` port; on AWS the read is `services.aws.S3CompactorLeaseSource`), for `observability compactor status`: holder, sequence, renewal time and age, read in the bucket's region, or that the lease object cannot be read |
| `TeardownBackupService` | The pre-teardown save `down` runs once, never retried (`TeardownFlushService`: Phase A mirror and collector stop, Phase B flushes, Tempo drain, profiles report and annotations backup in parallel; each flush only flushes and waits, no verify checks); records logs and metrics in `ClusterState.tailFlush` the moment each succeeds, through one writer, and a save of every signal as complete (`saveCompletedAt`), which a re-run of `down` skips whole; `unsavedSignals(state)` is what `down --force` lists before the prompt |
| `TailscaleService` | Tailscale VPN setup on cluster nodes |
| `RegistryService` | Container registry management |
| `ClickHouseConfigService` | ClickHouse configuration |
| `SparkService` | Spark job submission (EMR) |
| `TemplateService` | K8s manifest template substitution |
| `InstallTemplateResolver` | Resolves install templates from profile dir, classpath, or `--from` path |
| `ObjectStore` | The object-store port: `put`, `get`, `list`, `delete`, `head`, and the store's URIs (`uriOf`, `parseUri`) |
| `ObjectStoreFiles` | File, directory and string transfers and existence checks over `ObjectStore`, with the progress events; it is also an `ObjectStore` |
| `RemoteOperationsService` | SSH execution (use sparingly, prefer domain services) |
| `HelmService`, `KubectlService` | helm and kubectl for kits and commands. They build argument lists and run them through `ClusterTooling` (`services/ClusterTooling.kt`): `SshClusterTooling` on the control node. No `host` parameter |

## Running Something On Every Host

`HostOperationsService` offers two ways to fan out across a cluster. Pick by what the command needs
to report, not by convenience:

- **`withHosts`** — the first failure aborts the command. Every host still runs; the remaining
  failures are attached as suppressed exceptions, so an operator fixing a multi-node problem sees
  all of them in one run. Use this when a partial result is not a meaningful outcome.
- **`collectFromHosts`** — returns a `HostResult` per host (`host` + `Result`) and throws nothing.
  Use this when the command reports per-host outcomes, or when hosts can legitimately end in
  *different* states — installed here, already present there. `services/cassandraversions/CassandraInstaller`
  is the reference implementation: it emits one event per host, and `cassandra install` / `cassandra use`
  throw once at the end if anything went wrong.

Results are keyed by position, never by alias — two hosts sharing an alias would otherwise
misattribute each other's failure.

Both take either a hosts map with a server type and alias filter, or a plain `List<ClusterHost>`
for hosts of mixed types (`up` passes every node when it pushes the environment files again
after db0 was replaced). Never pack a mixed list under one server type.

With `parallel = true` both run on at most `Constants.Scale.HOST_CONCURRENCY` (50) hosts at once,
through `services/BoundedParallel`; at 1,000 nodes one thread per host would open 1,000 SSH
sessions from the operator's machine. `up` does not fan out this way for node bring-up: each
node runs its own pipeline (`services/bringup/`), whose SSH steps share one session limit,
`Constants.Scale.HOST_CONCURRENCY`. AxonOps on the ready db nodes still uses `withHosts`.

## Invoking AMI-Baked Scripts At Runtime

Some scripts under `packer/` are not bake-time-only. The AMI build installs everything in
`packer/cassandra/bin/` onto the node's `PATH`, and the CLI runs three of them over SSH. The bake
installs no Cassandra version and no per-release AxonOps agent; every one arrives at runtime.

The CLI resolves everything (`services/cassandraversions/`: `CassandraVersionResolver` picks the
source, URL, JDK and Python; the cluster state holds the record) and passes it as arguments, so no
script reads a version file:

- `install-cassandra-version <name> --url URL [--fallback-url URL] [--cache-uri URI] [--verify-checksum] [--reinstall]`,
  or `--url GIT --branch B --java N [--ant-flags F]` for a git build. `--verify-checksum` (an ASF
  release only) checks the tarball against the strongest checksum ASF publishes beside it. Run by `CassandraInstaller` for
  `cassandra install`, `cassandra use` and `CassandraNodeRestorer` (a replaced db node; nothing calls
  the restorer yet, issue 1158 wires it into `up`).
- `use-cassandra <version> --java N --python X.Y.Z`. Both flags are required; the script checks every
  argument before it changes anything.
- `install-axonops-agent <X.Y|name> <java> --cache-prefix URI` (a name with no X.Y, such as
  `cep-45`, takes its release from the install's `apache-cassandra` jar), run by `cassandra start` through
  `AxonOpsAgents` before Cassandra starts anywhere. Exit 0 prints the agent name last; exit 3 means
  AxonOps ships no agent for the release and JDK and prints the ones it ships.

Consequences when editing those scripts:

- They are a **contract with Kotlin callers**, not just with the packer provisioner. Changing their
  flags or output breaks a command.
- Build the remote command with `String.shellQuote()` (`common/ShellQuoting.kt`) — arguments can
  carry URLs, branch names, and ant flags.
- They have shell unit tests (`*.test.sh` next to each script) run by `./gradlew testCassandraScripts`
  and in CI. Update them with the script.

## Output

See the root `CLAUDE.md` for output conventions (events vs `println()`).

A command that fails must exit non-zero: scripts and test plans read the exit code, not the text.
When the command has already told the user what went wrong through its own typed event (a query
error, a per-host failure), throw `kernel/CommandFailedException` after emitting it. A read-only display command that has no event prints the failure and throws in one call, `PicoBaseCommand.failWith(message, cause)`; never throw a bare `CommandFailedException` whose message nobody printed, because the reporter prints nothing for it. The executor
returns the error exit code and does not print the failure a second time. Any other exception is
reported through `services/CommandFailureReporter`: when a registered provider error handler recognises it anywhere in the cause chain (AWS credentials or permissions), the user sees `Command.ProviderError` with a remedy; otherwise `Command.ExecutionError` with the cause chain. The same reporter serves the lifecycle, the top-level dispatch and Picocli's handler, so `Main` holds no error handling.

A command that runs another command through `CommandExecutor.execute` gets an exit code back, not an exception: the executor has already printed the nested failure. Never ignore that exit code. Use `PicoBaseCommand.runNested(executor, command)`, which emits `Event.Command.NestedCommandFailed` and throws `CommandFailedException` on a non-zero exit. `build-image` checks each phase the same way and emits `Event.Ami.BuildPhaseFailed`.
See [`events/CLAUDE.md`](../events/CLAUDE.md) for the event hierarchy and how to add new events.
