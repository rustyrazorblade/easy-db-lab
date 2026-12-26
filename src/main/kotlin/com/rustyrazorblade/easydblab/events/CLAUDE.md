# Events Package

This package implements the structured event bus system for all user-facing output.

## Architecture

```
Command/Service → eventBus.emit(Event.Domain.Type(...)) → EventBus → EventListeners
                                                                    ├── ConsoleEventListener (stdout/stderr)
                                                                    └── RedisEventListener (pub/sub, optional, best effort)

metrics stream → RedisSamplePublisher → RedisPublisher (Metrics.Sample only; never through the bus)
```

The console and, when `EASY_DB_LAB_REDIS_URL` is set, Redis are the only destinations.

## Files

`Event.kt`, `EventBus.kt`, `EventContext.kt`, `EventEnvelope.kt`, `EventJson.kt`, `EventListener.kt` and the events' value types live in the `target-api` module (`target-api/src/main/kotlin/.../events/`), under the same package. The listeners and the Redis code stay in root.

| File | Purpose |
|------|---------|
| `Event.kt` | Sealed interface hierarchy: one sealed sub-interface per domain (listed below), each holding that domain's concrete event types |
| `EventBus.kt` | Central dispatcher: `emit(event)` → wraps in `EventEnvelope` → dispatches to listeners |
| `EventContext.kt` | Stack-based `ThreadLocal` for tracking current command name |
| `EventEnvelope.kt` | Wraps `Event` + timestamp + commandName; serializable to JSON |
| `EventJson.kt` | Writes and reads an `EventEnvelope` as JSON over a given serializers module; root binds it on the registry's |
| `EventListener.kt` | Interface: `onEvent(envelope)`, `close()` |
| `ConsoleEventListener.kt` | Writes `event.toDisplayString()` to stdout (or stderr for errors) |
| `RedisEventListener.kt` | Publishes JSON envelopes to Redis pub/sub (conditional on env var); best effort after startup |
| `RedisEndpoint.kt` | Parses `EASY_DB_LAB_REDIS_URL` (`redis://host:port/channel`) into host, port and channel, with the default channel. Only `redis://` with no user name or password is accepted (the connection uses no TLS and no auth); `url` is redacted anyway. An unusable value throws `RedisConfigurationException`, which `Main` reports like `RedisUnavailableException` (both are `RedisStartupException`) |
| `RedisPublisher.kt` | The one Redis connection of the process; its constructor pings and throws `RedisUnavailableException`, whose message names `EASY_DB_LAB_REDIS_URL` and the URL |
| `RedisConfiguration.kt` | `NotConfigured` or `Configured(endpoint)`, read once from the environment (Koin singleton) |
| `RolloutBlock.kt` | Why a rollout wait ended early (`RolloutBlock`, its `RolloutBlockCause`) and a pod a timed-out wait still waits on (`UnreadyPod`), carried by `K8s.RolloutBlocked` and `K8s.RolloutsTimedOut` |
| `InvalidMetricName.kt` | One bad `--metrics` entry (position, value, reason), carried by `Metrics.InvalidNames` |

## Event Hierarchy

Events are organized by domain as sealed sub-interfaces of `Event`:

- `Event.Provider` — the one open member. A target module's own events implement it, live in that module, and are registered in its plugin's serializers under `polymorphic(Event::class)`. The registry fails at load when two plugins, or a plugin and a neutral event, hold one serial name. `TargetContractTest` checks that every `Event.Provider` class in a plugin's main classes is registered and round-trips. AWS holds none until 5c moves its domains.
- `Event.Cassandra.*` — Database lifecycle (start, stop, restart) and versions. `cassandra list` is a read-only display: it prints its table, its stale-cache notes and its unreachable nodes with `println()` and emits no event. `UseSideEffects` (before `cassandra use` starts: the version, the patch file, the targeted hosts, the hosts that download it first, the JDK each node runs it on, and the `--java` override). The errors: `UseNotActivated` (the version was installed on some nodes but failed on others, so it was activated on none), `VersionActivationFailed` (one node: `use-cassandra` failed), `UseConfigNotApplied` (the version switched but the config download or update failed), `VersionInstallFailed` (host, version, the URLs tried, the reason), `VersionRecordMismatch` (the version is already installed with other build parameters than those requested; one difference per field, nothing changed), `ReinstallRefusedRunning` (`install --reinstall` of the version the node is running), `AxonOpsAgentNotShipped` (AxonOps ships no agent for that release line and JDK; names `start --skip-axonops`), `AxonOpsAgentInstallFailed`, `AxonOpsDropInUnreadable` (`cassandra use` could not read a switched node's AxonOps drop-in, so its next restart may load the old agent), `AxonOpsDropInNotWritten` (the same, when the drop-in write failed; names the agent), and `RestoreNeedsCredential` (`CassandraNodeRestorer`: a replaced node's version is recorded with a redacted URL credential, so it names the `install --reinstall --url` to run). A stale ASF or cassandra-builds cache is no event: `cassandra list` prints it, and the resolver puts it in the unknown-version error
- `Event.Profiling.*` — Runtime async-profiler control on Cassandra nodes (start/stop, attach and shipping health, fetch/flamegraph)
- `Event.K3s.*` — K3s cluster management
- `Event.Cilium.*` — Cilium CNI operations
- `Event.K8s.*` — Kubernetes operations. The rollout wait (`waitForRollouts`) emits `RolloutsWaiting` (the workload names), `RolloutsProgress` (elapsed seconds and the workloads still pending; when that set changes, and every `Constants.Scale.PROGRESS_INTERVAL_SECONDS`), `RolloutsComplete`, and two errors, each emitted before the wait throws: `RolloutBlocked` (a `RolloutBlock`: workload, pod, node, cause, reason, container, restarts, NotReady seconds, last exit code and reason, and the count of other pods failing the same way) and `RolloutsTimedOut` (the timeout, the pending workloads and their reasons, and the `UnreadyPod`s with node and state, capped per workload, with a count of the rest)
- `Event.Infra.*` — AWS infrastructure (VPC, subnet, security group)
- `Event.Ec2.*` — EC2 instance operations
- `Event.Emr.*` — EMR/Spark operations
- `Event.OpenSearch.*` — OpenSearch domain management
- `Event.S3.*` — S3 object store operations
- `Event.Grafana.*` — Grafana dashboard deployment, and `CompactorAgentPrepared` (the compactor agent jar's host path, and whether it was uploaded)
- `Event.Backup.*` — Backup/restore operations
- `Event.Registry.*` — Container registry operations
- `Event.Tailscale.*` — Tailscale VPN operations
- `Event.AwsSetup.*` — AWS resource setup (IAM roles, etc.)
- `Event.Stress.*` — Stress testing operations. `JobStarted` (from `cassandra stress start`, once the pod runs) carries `host`, the alias of the node the stress pod runs on. `JobCompleted(jobName, host, outcome, durationSeconds)` comes only from `metrics stream`: once for each job it saw running that has finished; `outcome` is `StressJobOutcome`, `succeeded` or `failed` on the wire
- `Event.Service.*` — SystemD service management
- `Event.Provision.*` — Cluster provisioning orchestration, including the pre-launch capacity checks: `LaunchCapacityVerified`, and the errors `VcpuQuotaInsufficient`, `NetworkInterfaceQuotaInsufficient`, `SubnetAddressesInsufficient` (each with needed, available and shortBy), `InstanceTypeNotOffered`, `TooManyAvailabilityZones` and `LaunchDryRunRefused` (AWS's code and message); `VcpuQuotaNotChecked` names a type whose family has its own quota. `InstanceCapacityShortage` (an error; node role, instance type and availability zone) replaces `InfrastructureFailure` when a launch fails with `InsufficientInstanceCapacity`. The per-node bring-up (`services/bringup/`) emits `NodeStepStarted` and `NodeStepCompleted` (alias, step, attempt; both `showOnConsole() = false`, so they reach Redis only), `NodeStepFailed` (an error; attempt of maxAttempts, reason, willRetry), `NodeReplacing` (alias, old instance, failed step, reason, replacement of limit), `NodeReplaced` (old and new instance, private IP), `AttemptAbandoned` (an error; alias, step, attempt and the grace in milliseconds: an interrupted attempt still running after `BringUpTiming.attemptStopGrace`, left behind), `PipelinesAbandoned` (an error; the aliases whose pipelines were still running `BringUpTiming.pipelineStopGrace` after the bring-up ended, and the grace in milliseconds; `up` goes on without them), `NodeReplaceFailed` (an error; old instance, the phase that failed: `terminate`, `capacity-check`, `launch` or `record` (the state write after a launch; the reason names the launched instance), reason, and whether the old instance is still kept), `NodeReady` (instance, elapsed seconds, replacements), `NodeFailed` (an error, emitted the moment a node fails for good: alias, step, reason, last instance and whether it is kept, and `outputTail`, the last lines its last instance printed), `ControlNodeFailed` (an error; the control node, its step and reason, and its `outputTail`; every instance is kept and `up` fails), `NodesFailed` (an error; one `FailedNode` per alias with its step, reason, last instance and whether that instance is kept; each prints as one line, with the first line of its reason), `ControlPlaneUnhealthy` (an error; latency, or null when unreachable, rejections and both limits), `ControlPlaneHealthy` (how long it was unhealthy), `ControlPlaneGateOpen` (seconds waited, and every condition that held, the network plugin's among them), `ControlPlaneGateTimedOut` (an error; each condition still false) and `BringUpProgress` (every `Constants.Scale.PROGRESS_INTERVAL_SECONDS`: elapsed, total, nodes per step, joins in flight against the limit, ready, replaced, failed, the `ControlPlaneState`, and the control node's current step while its pipeline runs; the total counts only the db and app nodes being brought up)
- `Event.Command.*` — Command execution and general command output. `Command.ProviderError(provider, kind, detail, remedy, response)` (an error; `response` holds the service, error code, HTTP status and request id when the provider answered) is what `CommandFailureReporter` emits when a registered `ProviderErrorHandler` recognises a failure (`kind` is `credentials`, `permission-denied` or `unavailable`); any other failure is `Command.ExecutionError`. `Command.WorkspaceTargetMismatch(workspaceLocation, activeProfile, activeSource, activeLocation)` (an error; the locations are display strings such as `aws us-west-2`, never the polymorphic `Location`, so the event needs no target serializers) is what `WorkspaceTargetCheck` emits before it throws `CommandFailedException`; it emits it only when the locations differ; a profile that is not the directory's binding is refused before it, with `Setup.WorkspaceBindingRefused`. A VPC restore whose backup is at another location emits `Backup.RestoreLocationMismatch` instead (with the active source and `workspaceBound`, which pick how its remedy says to choose another profile), and a restore into a directory bound to another profile emits `Setup.WorkspaceBindingRefused`
- `Event.Status.*` — Cluster status display sections
- `Event.Teardown.*` — Cluster teardown lifecycle, including `DryRunPreview` (the resources `down --dry-run` would delete) and `DryRunDeviceRemovalPreview` (the tailnet device it would remove when the VPC is already gone), and the errors `DataBucketMetricsDisableFailed` (bucket and AWS reason; the data-bucket request-metric teardown failed) and `DataBucketDiscoveryFailed` (reason; `down --all` could not list data buckets). `ClusterStateUpdateFailed` (reason; `down` removed the infrastructure but could not read or write state.json). A bucket whose delete throws is reported as `S3.DataBucketKept`
- `Event.Ami.*` — AMI pruning, listing, validation, and builds: `BuildPhaseFailed` (a `build-image` phase exited non-zero) and `BuildAttemptFailed` (one `packer build` attempt failed: template, `buildId`, `region`, attempt of maxAttempts, `sessionDropped`, `willRetry`, Packer's reason, the attempt's log path or null when it wrote none, `builderState` (`not-found`, `terminated`, `kept`, `lookup-failed`, `terminate-failed`, `cleanup-failed`), `builderInstanceIds`, `builderError` and `keepOnError`; the builder line prints the terminate command or how to find the build's instances when they may still be running; an error only when `willRetry` is false; only a dropped session is retried, and not when the builder could not be cleared)
- `Event.Docker.*` — Container lifecycle operations
- `Event.Metrics.*` — `metrics stream`: `Sample` (name, entity, value; published straight to Redis by `RedisSamplePublisher`, never through the bus or to the console), `MetricFailing` (an error: a metric started failing, once per run of failures), `MetricRecovered`, `RedisReconnected` (Redis failed and came back; the URL, the reason and the samples the cycle dropped), and the errors that stop the command: `InvalidNames`, `RedisNotConfigured`, `RedisLost`, `NoRunningCluster`
- `Event.Setup.*` — Profile setup and initialization, including `DestinationSelected` (the picker chose a new profile's destination, `Destination: AWS`; a saved profile never emits it), `DestinationNotEnabled` and `InitNotAvailable` (errors: `init` on a preview destination the `EASY_DB_LAB_PREVIEW_DESTINATIONS` gate does not name, or on one whose `init` is not built yet), `UnknownPreviewDestination` (an error: the gate holds an entry that names no known type; the entries and the known types) and `NoDestinationEnabled` (an error: a new-profile setup found every destination a preview the gate does not name; the preview types), `AnswerNotAccepted` and `PromptAttemptsExhausted` (an answer `SetupPrompts.askUntilValid` rejected, with its reason and try number, and the last try failing), `SetupModuleConflict` (an error: a destination's setup module binds a type the setup bridge provides), `SetupFlowUnavailable` (an error: no setup flow is bound for the picked destination's type, or two are), `InteractiveTerminalRequired` (an error: setup asked for a hidden answer and the process has no interactive terminal; the profile and the prompt, from `output.NoInteractiveTerminalException`), `S3BucketUnused` (another command saved its account bucket while this one was creating its own; names the unused, empty bucket and the saved one, and nothing deletes the unused one) and `CleanRefusedLiveInfrastructure` (an error: `init --clean` found live AWS infrastructure for the workspace's cluster and refused; the VPC ID, the instance IDs and a count of the other resources), `ProfileFileUnreadable` (an error: `state.local.json` or `default-profile` cannot be read and the active profile's resolution depends on it; the source, the file, the reason and the source's remedy), `WorkspaceProfileMissing` (an error: the workspace holds a `state.json` and no `state.local.json`; the file, the saved profile names, and the remedy to restore it with the workspace's profile), `WorkspaceBound` (`services/WorkspaceBinding` bound the directory to a profile: the directory, the profile and what chose it) and `WorkspaceBindingRefused` (an error: a binder found the directory bound to another profile; both profiles, the requested one's source, which picks whether the text says to unset or set `EASY_DB_LAB_PROFILE` (only the variable outranks a binding), and whether the directory holds a `state.json`, without which `clean` unbinds it), `SetupNameNotActive` (an error: `profile setup --name` in the REPL names a profile that is not the REPL's), `SetupNameInvalid` (an error: `profile setup --name` names a value that breaks the profile name rule), `ProfileUseRefused` (an error: `profile use` or `profile use --global` named no saved profile, or a name that breaks the profile name rule; the saved names), `ProfileNotSetUp` (a command needs the active profile, which is not set up, so setup starts; the profile, where its name came from and the saved names; a first run with nothing saved emits none) and `DefaultProfileSet` (`profile use --global` wrote the account default; the profile)
- `Event.Ssh.*` — SSH tooling faults (`SsmToolsMissing`). It holds no command, upload or output events: what a remote command prints is node output (see below), never an event
- `Event.Platform.*` — Platform substrate operations (StorageClass, PVs, info), and the pod network sysctl policy `up` applies (`services/PodNetworkTuning`): `PodSysctlPolicyReady` (the policy and the injected sysctls), and the errors `PodSysctlPolicyNotApplied` (the policy and the API server's reason), `PodSysctlPolicyNotInEffect` (the policy, the keys a dry-run pod still lacked, the timeout, and why the last probe got no pod back: the API server's refusal, or why it could not be reached) and `PodSysctlProbeFailed` (the probe threw an error that is neither, so `up` stopped without waiting)
- `Event.Install.*` — Kit scaffold generation. `Refused` (`kit install` refused a value before writing anything: a reserved or invalid kit name, or a kit-ref target without what the kit needs; it displays the reason alone, and the command then throws `CommandFailedException`, so the reporter adds no exception-class line)
- `Event.Kit.*` — Kit phase execution (script and step start/finish/failure, `Kit.ShellStepFailed` for a shell step that exited non-zero with its exit code and last output lines (carried as data only: the output was already streamed, so the console line does not repeat it), metrics registration, hooks, requirements, `Kit.HelmReleaseKept` when a `helm-uninstall` step keeps an operator another kit instance still uses, `Kit.CollisionDetected` when a collision-checked kit is started while already running, `Kit.StopIncomplete` when its pods outlive the wait after `stop` or `uninstall` (its `phase` field names which), `Kit.StopUnverified` when the cluster cannot be queried during that wait, and `Kit.LoadFailed` (an error: a kit whose `kit.yaml` could not be loaded at startup was skipped; its kit name, the file and the error)) and `Kit.EndpointsAvailable`, the declared endpoints resolved to node private IPs after a successful start, with `unserved` (`Kit.UnservedEndpoint`: name and reason) for each endpoint served by one pod that no pod serves yet; `Kit.TargetNotServed` (an error: a phase did not run because a kit-ref target, an installed kit or a reserved `cassandra` / `opensearch`, does not serve an endpoint; kit, phase, target kit, endpoint, reason and remedy); `Kit.TargetUnusable` (an error: a non-teardown phase did not run because a kit-ref target's `kit.yaml` is missing or does not decode; kit, phase and reason)
- `Event.Cleanup.*` — Per-node kit cleanup progress and completion
- `Event.Server.*` — The REST status server: `Ready` (the `/status` and `/swagger` URLs, once it is bound) and `InfrastructureGone` (shutdown when the cluster's VPC no longer exists). There is no MCP domain.
- `Event.Sql.*` — Shared SQL query results, used by every SQL kit command; `Sql.EndpointNotServed` (an error: no node serves the endpoint, so no statement ran; kit, endpoint and reason)
- `Event.Proxy.*` — The SOCKS5 tunnel as `socks start` and `socks stop` manage it: `TunnelReady` (the port, and whether a running tunnel was reused; `up` emits it too for the tunnel it starts or reuses), `TunnelNotNeeded` (the cluster's `networkMode`, `tailscale` or `direct`, needs no tunnel; each has its own text), `NoRunningCluster` (an error: nothing to tunnel to), `TunnelStopped` (the PID), `TunnelStopFailed` (an error: the verified tunnel process did not end; it stays recorded), `NoTunnelRunning` (nothing recorded, or the recorded PID is gone or now another process's, and no orphaned ssh of it runs). `down` reports the same stop as `Teardown.Socks5ProxyStopped` or `Teardown.Socks5ProxyStopFailed`. `ProcessSocksProxyService` itself emits `TunnelReplaced` (a recorded tunnel failed the reuse check and a new one started: the old port, the new port, and a `ReplaceReason` of `gateway-changed`, `unreachable`, `process-gone`, `pid-reused` (a live process holds the recorded PID but is not the tunnel script) or `ssh-config-changed`; its text tells the user to change the browser's SOCKS port) and `SupersededTunnelStopFailed` (an error: the tunnel being replaced did not stop; its PID and port), for every caller of `ensureRunning`
- `Event.Report.*` — Test documents: `DocumentsUploaded` (each stored document's name and the store's URI for it, and the rebuilt index's URI), from `report upload`
- `Event.Ingress.*` — SSH ingress rules that `ingress allow` and `ingress revoke` change, one event per CIDR (canonical, e.g. `203.0.113.7/32`; `detected` is true for this machine's detected public IP): `RuleAdded`, `RuleAlreadyPresent`, `RuleRemoved`, and the errors `RuleNotFound` (revoke found no rule), `RuleChangeFailed` (AWS refused one CIDR; `action` `allow`/`revoke` and AWS's reason). One error per precondition that stops the command before any rule changes: `InvalidCidrs` (every bad value and its reason), `PublicIpDetectionFailed`, `NotInWorkspace`, `NoSecurityGroupInState`, `SecurityGroupNotFound`. `up` keeps reporting its own rules as `Infra.SecurityGroupRuleConfigured`, which `AwsInfrastructureService` emits once per rule it adds; the provider emits no rule event
- `Event.Message` / `Event.Error` — Generic types (kept for tests only, zero production usage)

## Adding New Events

1. Add a new `@Serializable data class` inside the appropriate sealed sub-interface in `Event.kt`
2. Implement `toDisplayString()` returning the exact user-facing output string
3. If it's an error event, override `isError(): Boolean = true`. If it comes in high volume and exists for subscribers only, override `showOnConsole(): Boolean = false`: `ConsoleEventListener` skips it (unless it is an error) and Redis still gets it
4. Use `eventBus.emit(Event.Domain.NewType(...))` at the call site
5. Serialization is automatic via `@Serializable` sealed interfaces

Example:
```kotlin
// In Event.kt, inside the Cassandra sealed interface:
@Serializable
data class Decommissioning(val host: String) : Cassandra {
    override fun toDisplayString(): String = "Decommissioning $host..."
}

// In service code:
eventBus.emit(Event.Cassandra.Decommissioning(host.alias))
```

## Serialization

`EventJson` (`target-api`) is the one writer and reader of the wire format: kotlinx.serialization with `classDiscriminator = "type"`, over the target registry's merged serializers (`TargetPlugins.serializers`). Root binds one in `TargetPluginsModule`; `RedisEventListener` and `RedisSamplePublisher` take it. `EventEnvelope` has no static encoder. A neutral event serializes because the sealed hierarchy is `@Serializable`. A target's own event (`Event.Provider`) serializes because the sealed serializer falls back to the module for a class it does not know. Wire format:

```json
{
  "timestamp": "2026-02-23T10:15:30.123Z",
  "commandName": "start",
  "event": {
    "type": "Cassandra.Starting",
    "host": "cassandra0"
  }
}
```

## Redis Integration

Set `EASY_DB_LAB_REDIS_URL=redis://host:port/channel` to enable Redis pub/sub. Events are published as JSON envelopes.

- **At startup** `CliRun` builds the `EventBus` right after Koin starts, once per run (`profile setup --name` runs the CLI twice). `RedisPublisher` pings Redis then; when Redis does not answer, `CliRun` prints the `RedisUnavailableException` message (it names `EASY_DB_LAB_REDIS_URL` and the URL) and exits 1 before any command runs (`StartupRedisCheck`).
- **After startup** `RedisEventListener` is best effort for every command: a failed publish is logged and the event dropped, and the command keeps running.
- **`Metrics.Sample`** never goes through the bus. `metrics stream` publishes it through `RedisSamplePublisher` on the same shared `RedisPublisher`, so samples never reach the console and the stream sees a Redis failure directly.

## Migration Status

**Migration complete.** All production code uses domain-specific typed events — there are zero `Event.Message` or `Event.Error` usages in production code. `Event.Message` and `Event.Error` are retained in `Event.kt` only for test convenience.

### Design Rules
- **Events represent domain facts — things that happened.** Use events for lifecycle transitions: something started, stopped, failed, was created. Do NOT use events for status displays, tabular output, or informational strings. If you're showing "current state" rather than "something happened", use `println()` directly.
- **Data-only constructors**: Event fields carry structured data, NOT pre-formatted display strings. `toDisplayString()` constructs human-readable output internally.
- **`data object` for no-data events**: Events with no meaningful fields use `data object` (e.g., `data object CreatingPvs : ClickHouse`).
- **Error events**: Override `isError() = true` so `ConsoleEventListener` routes to stderr.
- **Raw output is never an event.** What a node's script or a remote command prints, a pod's logs, query rows and job output are text, not domain facts. Node lines go through `output/NodeOutput` (`ConsoleNodeOutput`: each line redacted and printed as `[alias] text`, the tag padded to the longest alias seen, hidden under `quietly`, with a per-node tail of the last `Constants.NodeOutput.TAIL_LINES`, stderr lines kept as `stderr: text`, each entry cut to `Constants.NodeOutput.TAIL_ENTRY_CHARS`; `reset(alias, instanceId)` starts a new tail for an instance and a stale instance's lines are printed but not kept; a `notice` (an upload, `no output`) is printed and never kept, a `mark` (a retried command or bring-up attempt) is printed and kept); single-source results (`cassandra cql`, `stress info`/`list`/`fields`) use `println()`. Removed for this reason: `Ssh.ExecutingCommand`, `Ssh.ExecutingHiddenCommand`, `Ssh.CommandOutput`, `Ssh.UploadingFile`, `Ssh.UploadingDirectory`, `Cassandra.NodetoolOutput`, `Cassandra.PatchOutput`, `Cassandra.PatchStderr`, `Cassandra.CqlQueryOutput`, `Logs.QueryResults`, `Logs.QueryInfo`, `Logs.QueryFailed`, `Logs.QueryTips`, `Logs.NoLogsFound`, `Emr.StepQueryFailed`, `Emr.StepQueryTips`, `Emr.StepNoLogsFound`, `Emr.QueryingStepLogs` (`logs query` and `spark logs` print with `println` and throw `CommandFailedException`), `Stress.CommandOutput`, `Stress.PodLogOutput`, `Stress.PodLogHeader`, `Stress.PodLogsEmpty`, `Stress.PodLogSeparator`. A failure event about a node may carry that node's tail as data: `Provision.NodeFailed`, `ControlNodeFailed` and `InstanceSetupFailed` have `outputTail` (empty by default), rendered as `last output of <alias>:` and the indented lines under the reason

## Layer rule

This package depends only on `events`, `common` and `kernel` (plus JDK and third-party types). It names no listener, adapter, service or command package. `architecture/PackageBoundaryTest` enforces this with an allowlist of those three packages, so a new adapter package is caught without a change to the rule.
