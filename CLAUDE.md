- **This is a testing and fast-iteration tool, not a production tool.** easy-db-lab exists to spin up throwaway clusters and iterate quickly on testing Cassandra builds and fixes.  Optimize for iteration speed and simplicity.  Do not gold-plate features with production hardening the tool does not need — credential rotation, key revocation on live hosts, audit trails, and similar — when it adds friction without value; the clusters are ephemeral and single-operator.  This never licenses leaking secrets or disabling functionality (see the rules below); it means not building production concerns this tool does not have.
- **Clusters are ephemeral by design.** easy-db-lab spins up temporary test clusters that are destroyed after use. There is no production data, no long-lived deployments, and no users who need to migrate. **Do NOT warn about backwards compatibility** when reviewing PRs or planning changes — it is never a concern here.
- **Do not design for S3 being unavailable.** S3 outages happen about once every two years, and the owner accepts the risk of data loss when one does. Do not write code, checks, retries, tests, spec requirements, or review findings for S3 outages or other failures that do not happen in practice. This covers teardown too: `down` flushes every backend, waits until all the data is flushed, and does not destroy the environment if the flush did not finish. It does nothing else. Never add verify checks to it (for example, "every local file exists in S3", "the backend is running", or "a counter did not move").
- **Large `storageSize` defaults in kit.yaml (e.g. `10Ti`) are intentional and correct.** Clusters use Local Persistent Volumes via the `local-storage` provisioner, which does not enforce PVC capacity — the declared size is metadata only and does not affect real disk usage. **Never flag large storage defaults as excessive, wasteful, or a bug** during code review or planning.
- **Long-term goal: cloud-provider agnostic.** The tool moves toward AWS, GCP, Azure, and existing K8s clusters (for example EKS, where the tool creates neither nodes nor the control plane). Factor this into every design. Keep provider types (EC2 instance ids, AWS SDK types, `providers.aws.*`) behind ports with provider-neutral names and types; the adapter carries the provider name (`Ec2InstanceFleet`), the port never does. Keep K3s-specific bootstrap steps behind their own seam, because an existing cluster skips them. Do not build a second provider unasked; only do not add new coupling.
- This is a **general purpose database test tool**, not a Cassandra-specific tool. It supports Cassandra, ClickHouse, OpenSearch, TiDB, and more. In user-facing text (docs, error messages, comments), use "database" or "db" instead of "Cassandra" unless referring to Cassandra-specific functionality. The `ServerType.Database` / "db" node type is the generic database node — don't assume it's always Cassandra.
- **Never assume the source checkout is available.** Most people install this tool with Homebrew. They have no repo, no working tree, and no `build/` directory. Any feature that scaffolds, generates, or reads files must work entirely from resources packaged in the distribution. Never bind-mount a repo directory, read a path inside the repo at runtime, or design a workflow that only works for someone with a clone.
- **Never open a workspace file by a bare relative name; resolve it against `Context.workingDirectory`.** `state.json`, `state.local.json`, `kubeconfig`, `environment.sh`, `setup_instance.sh`, `cassandra-jmx-rules.yaml`, `axonops-workbench.json`, `authorized_keys/`, the Cassandra version conf directories, `profiles/` and `logs/` are all `context.workspaceFile(NAME)`, and Koin bindings derive from `get<Context>().workingDirectory`. `Context.workingDirectory` is required and absolute; only `StartupInputs.fromProcess()`, called once by `Main`, reads `user.dir`. `Context.workspaceFile` refuses a blank or absolute name, any name that normalizes to the workspace itself or outside it, and any name whose directory reaches outside the workspace through a symlink. Delete a workspace path with `File.deleteWithoutFollowingLinks()` (`common/LinkSafeDelete.kt`), never `deleteRecursively()`, which follows directory links and deletes their targets; it throws an `IOException` naming the path when anything cannot be deleted, so the command fails. Open a workspace file for writing with `Context.workspaceFileForWrite` / `resolveInWorkspaceForWrite` (`WorkspaceKubeconfig.fileForWrite` for the kubeconfig), which removes a final symlink first so the write cannot land outside the workspace; an atomic-rename write is already safe. Read a workspace file whose content decides what the CLI does (`state.local.json`) with `resolveFileInWorkspaceForRead`, which also refuses a final link that leads outside the workspace or nowhere. A workspace file that must never be replaced (`state.local.json`, the directory's binding) is created with `CREATE_NEW` and `NOFOLLOW_LINKS` (`WorkspaceLocalStateFile.bind`), so any entry at its name, a link included, refuses the write. A directory the CLI writes files into (`logs`, `profiles/<host>`, `bin`, the restored `k8s`, a version conf directory) is `Context.workspaceDir` / `resolveDirInWorkspace`, which also refuses the directory when it is itself a link that leads outside the workspace; never `File(context.workspaceFile(dir), name)`. A cleanup delete after a failure is `File.deleteAfterFailure(primary)`, which attaches a failed delete to `primary` as suppressed so the real error stays the one reported. `kit uninstall` deletes only a directory that holds a `kit.yaml` (`WorkspaceKitScanner.isInstalledKit`) and is listed under exactly the typed name (`listsExactly`). Check a typed kit name, kit-ref target or extension value with `requireKitName` (`services/KitName.kt`; a kit name that `kit install` writes also passes `requireInstallableKitName`, which refuses the reserved kit-ref targets `cassandra` and `opensearch` and any name that is not a DNS-1123 label of at most 53 characters). Workspace file names live in `Constants.Workspace`. The workspace kubeconfig is `WorkspaceKubeconfig.file(workspace)` (absolute; it is also the `__KUBECONFIG__` kit template variable, which kit scripts do not use: they read the process `KUBECONFIG`). The compiler is the guard: `ClusterStateManager` and `EMRSparkService` take the path as a required parameter, and `K8sClientProvider` and `NodeSetupService` take the `Context`. A path the user types as an argument (`upload-keys <dir>`, `cassandra build [<dir>]`, `cassandra write-config [file]`, `cassandra update-config [file]`) resolves against the process's current directory.
- **Never encode a personal or machine-specific path.** Any directory outside this repo — where a user keeps a database checkout, a scaffolded workspace, or test output — is a parameter, never a constant. A path named in conversation is an example of usage, not a requirement to hardcode. Take it as an argument and default it to the current directory.
- This is a command line tool.  The user interacts by reading the output.  Do not suggest replacing print statements with logging, because it breaks the UX.
- **Structured user-facing output** uses `eventBus.emit(Event.Domain.Type(...))` with domain-specific typed events. Events are defined as sealed data classes in `events/Event.kt`, one sealed sub-interface per domain (listed in `events/CLAUDE.md`). See [`events/CLAUDE.md`](src/main/kotlin/com/rustyrazorblade/easydblab/events/CLAUDE.md). **Events are for things an external system would need to be aware of** — lifecycle transitions, state changes, failures. If a Redis subscriber would have no reason to care, it is not an event.
- **For pure informational output** with no associated event type (e.g. help text, plain status lines), use Kotlin's `println()`. **Never use `System.out` directly** — `println()` is the idiomatic Kotlin equivalent and writes to stdout.
- **Node output** — what a node's script, a remote command or a pod prints — goes through `output/NodeOutput` (`line`, `notice`, `passthrough`), which prints each line tagged `[alias] ` and keeps a short per-node tail for failure events. It is never an event and never reaches Redis. `DefaultRemoteOperationsService` writes to it for `executeRemotely(output = true)`; `up`, `init` and `setup-instances` hide it with `--quiet`.
- **Read-only display commands** (`info`, `list`, `show`, `describe`, and equivalents) produce pure output — no state changes, no domain facts occurred. Use `println()` directly in `execute()`; do **not** model the output as an event. A useful heuristic: if the command's name is a noun or `show`/`info`/`list`/`describe`, it almost certainly belongs in this category. Examples: `kit info`, `kit list`.
- **Do NOT use `Event.Message` or `Event.Error`** — these generic types exist only for test convenience. When emitting events, always use domain-specific typed events with structured data fields.
- Do not add logging frameworks to command classes unless there is a specific internal debugging need separate from user output.
- When logging is needed, use: `import io.github.oshai.kotlinlogging.KotlinLogging` and create a logger with `private val log = KotlinLogging.logger {}`
- **Never use Python for JSON parsing in shell scripts.** Use `jq` instead.
- **ABSOLUTE RULE: NEVER set, clear, or otherwise touch the `socksProxyHost` / `socksProxyPort` JVM system properties.** Not even temporarily with save/restore. These are JVM-global and capture **every** socket in the process — including the AWS SDK — routing it through the SOCKS tunnel. This caused a major incident and was deliberately removed in #725 (see the commit message and the `Socks5ProxySelector` KDoc). The proxy publishes **only** its port under `Constants.Proxy.PORT_PROPERTY`; cluster clients opt into the tunnel **explicitly and per-client** — Fabric8 via `config.httpsProxy = "socks5://127.0.0.1:{port}"` (`KubernetesClientFactory`), cluster HTTP via `Socks5ProxySelector` installed on that client only (`ProxiedHttpClientFactory`), the CQL driver via `SocksProxyNettyOptions`, and the JDBC `sql` command via `SocksTcpBridge` (a per-connection localhost→SOCKS TCP forwarder). Local shell tools — kit shell steps, phase scripts, hooks and `env.sh` shells — go through the workspace tool wrappers: `<workspace>/bin/{kubectl,helm,cilium,curl,skopeo,k9s,ssh,scp,sftp,rsync}`, one packaged POSIX script (`configuration/tool-wrapper.sh`, written by `ToolWrapperInstaller`) that sets that tool's proxy variables for its own call only, read from the proxy env file; the `ssh`, `scp`, `sftp` and `rsync` copies instead add `-F <workspace>/sshConfig` (rsync: `-ave "ssh -F <workspace>/sshConfig"`), leave proxy variables and `KUBECONFIG` alone, and exit 1 when the workspace has no `sshConfig`. Every kit process is launched through `KitProcessEnvironment`, which puts `<workspace>/bin` first on `PATH` and sets the absolute workspace `KUBECONFIG`. To route a **new** client type through the tunnel, give **that connection** an explicit `java.net.Proxy(SOCKS, ...)` / driver-native SOCKS option (or route it through `SocksTcpBridge`) — never a global property. This invariant is also encoded in the `SOCKS Proxy` requirement in `openspec/specs/networking/spec.md`.
- **ABSOLUTE RULE: NEVER delete the owner's data automatically.** Test results, observability data (metrics, logs, traces, profiles, annotations), backups, and exports are the owner's work product. No code, default, lifecycle rule, retention setting, compactor setting, TTL, or cleanup step may delete them unless the owner runs an explicit delete. This covers S3 lifecycle and expiry rules, `--retention-days`-style options, backend retention such as Tempo `block_retention` or Mimir and Loki compactor retention, and teardown cleanup. Ephemeral clusters are disposable; the data they produce is not. Never add automatic deletion as a feature, a default, or a "cost" optimization, and flag any existing automatic deletion as a critical bug. Compaction is not deletion. A compactor that writes a merged object holding all of its sources' data, and then removes those sources, loses nothing and is allowed. Retention, expiry, and any removal that is not replaced by a merged copy stay forbidden. Every compactor runs with retention off. The account compactor runs in every cluster with the node's instance role, so that role may delete under `mimir/`, `loki/` and `tempo/`; the IAM deny there was removed on purpose (issue 1048, design D3). This is an owner decision: do not flag it in reviews, and do not propose a separate compactor role, IRSA, session tags or a restored deny. The deny on `grafana/` and `reports/` stays.
- **Standing rule: shell-side state comes from the sourceable env file, never from JSON.** Any value a shell-side tool (the tool wrappers, `env.sh`, a kit script) needs is written by Kotlin to `<workspace>/.socks5-proxy.env` (`proxy/ProxyEnvFile`, the file's only writer: fixed `KEY=value` lines, merge-updated under an exclusive lock on `.socks5-proxy.env.lock` and replaced by an atomic rename). Today it holds `EDL_NETWORK_MODE` (`socks`, `tailscale` or `direct`: the cluster's `networkMode` from `state.json`, written by `ProxyEnvFile.recordNetworkMode` through `WorkspaceShellTools`, which installs the wrappers first and rewrites `env.sh` first in `up`, a VPC restore, and any write that converts an earlier release's file or finds no `env.sh`), `EDL_SOCKS_PORT` and `EDL_SOCKS_PID` (the tunnel script's PID; the last two are written after verification and removed together, as one `RecordedTunnel`). `EDL_TAILSCALE_ACTIVE` is only read, from a file an earlier release wrote (`true` reads as `tailscale`, anything else as `socks`); the first mode write replaces it. In `tailscale` and `direct` mode the wrappers and `env.sh`'s `with-proxy` run the real tool with no proxy variables set or cleared (an inherited `http_proxy` passes through untouched), need no tunnel and ignore a recorded one; an unknown mode fails with the `socks start` message. The wrappers, `with-proxy` and `socks5-status` (through `env.sh`'s `_edl_network_mode`) resolve the mode from the env file only and ignore an inherited value: `EDL_NETWORK_MODE` when the file sets it, else the legacy `EDL_TAILSCALE_ACTIVE`, else `socks`. A wrapper, `with-proxy` and `socks5-status` use the port only while `kill -0 "$EDL_SOCKS_PID"` succeeds, and otherwise fail with the `socks start` message. Shell code sources it; it never parses `.socks5-proxy-state` or any other JSON, and never needs `jq` for it. The CLI is the only proxy manager: `socks start` / `socks stop` (and every `@RequiresProxy` command, `up` and `down`) start, reuse, or stop the tunnel; `env.sh` and the wrappers never do.
- When we are working on a PR, and you find a bug, it should generally be fixed in that patch, NOT deferred. I am not interested in separate patches for bug fixes. If you find a bug, tell me about it, the default behavior should be to fix it.
- During the grilling session, ask one question at a time.
- During reviews, flag any loosening of detekt rules as MAJOR issues.
- During reviews, flag a custom Kotlin lexer or source-text scanner that enforces a code boundary as a MAJOR issue: boundaries are held by the project structure and ArchUnit.

## Project Organization

### Project Modules

The Gradle project has six modules, and the `build-logic/` included build that holds their build rules:
- **Root module** (`:`) — the main CLI application. It depends on `target-api` and `target-aws`, and on `target-aws-eks` with `runtimeOnly` only, and holds no AWS SDK dependency on its main classpath: a root main class that imports `software.amazon.awssdk` does not compile. Its test classpath holds no SDK either, so a root test that names an SDK type does not compile: the `target-aws` fixtures it uses expose no SDK type. The SDK rules are `SdkBoundaryRules` (the `aws-common` test fixtures); `SdkBoundaryTest` runs them in `aws-common`, with their controls, and in `target-aws` and `target-aws-eks`. `DistributionSmokeTest` (integration tier) unpacks `distTar` outside the checkout and checks that the `target-aws`, `target-aws-eks` and `aws-common` jars are in `lib/` and on the start script's classpath, then runs `profile show` from it.
- **`target-api`** — the provider-neutral API every deployment target builds on. It has no dependency on the root module. It holds the events, `EventBus` and `EventJson`, the target registry (`TargetPlugin`, `TargetPlugins`, `UnknownType`), the neutral `Constants`, `kernel/` with `kernel/retry`, `Context`, the profile choice (`ProfileSource`, `ProfileName`, `ProfileResolver`, `StartupProfile`, `ProfileFileCheck`, `WorkspaceLocalStateFile`, `AccountDefaultProfile`), the cluster model (`ClusterState`, `InitConfig`, `TargetInitConfig`, `ServerType`, `ClusterHost`) with `ClusterStateManager`, the target model (`Target`, `Location`, `Infrastructure`) with `ClusterStateFormat`, the profile model with `ProfileStore` and `SavedProfiles`, profile setup (`SavedSetup`, `ProfileSetupFlow`, `SetupFlowLookup`, and `setup/` with `SetupBridge` and `setupApplication`), the preview gate (`PreviewDestinations`, `ProcessEnvironment`), `TemplateService`, the ports (`ObjectStore`, `ClusterStoragePath`, `SshRoute`, `RemoteOperationsService`, `LokiQueryService`, `SparkService`, `CompactorLeaseSource`, `ClusterDatastores` with `ReservedDatastore` and `ClusterDatastore`, the port a reserved kit-ref target resolves through), `BuiltInCassandra` (the reserved `cassandra` target, read from the cluster state), the bring-up ports, `BuildSite`/`BuilderInstances`, Docker (`Docker`, `ContainerExecutor`), `network/`, `ExternalIpService`, `output/` (`NodeOutput`, `OutputHandler`, `Prompter`, `SetupPrompts`) and the neutral exceptions. Its packages keep their names, so moving a type here changes no import. `moduleContent.providerNeutral` is set: `checkModuleContent` fails on a provider-named class or package, nested binary names included (`Constants$AWS`), except the AWS events listed in `ModuleContentRules.AWS_EVENTS`, which #1304 moves out and deletes the list. Root keeps `Throwable.reason()` (`common/FailureReason.kt`), because it names fabric8. Its `testFixtures` hold the neutral test helpers: `NeutralKoinTest` (the Koin test base that root's `BaseKoinTest` extends), `NeutralTestModules` (captured output and an event bus), `InMemoryObjectStore`, `RecordingNodeOutput`, `TestPrompter`, `SetupBridgeDoubles`, `FixtureDestination`, `SetupModuleRules`, `TargetContractTest` (the abstract contract each target module's plugin test extends) and the `FixtureTargetPlugin` and `FixtureProviderEvent` stand-ins; root's tests get them through `testImplementation(testFixtures(project(":target-api")))`. Test functions in `testFixtures` use camelCase names.
- **`aws-common`** — the AWS library every AWS target builds on. It depends on `target-api` (as `api`) only, never on root, and holds no Koin module. It holds the credentials (`AwsCredentials`, `credentialsProviderFor`), `AWSClientFactory`, `AccountIdentity` (STS), `BucketOwnership` (HeadBucket with the expected owner, built from credentials profile setup just validated), `AwsErrorHandler`, the AWS retry policies (`RetryUtil`) with the `with*Retry` wrappers and `pollUntilOrTimeout`, `S3ObjectStore` and `S3Uri`, `AwsSetupPrompts`, `common/AwsConstants`, and the IAM policies (`AWSPolicy`, `IamPolicy`, `IamPolicySerializers`, `Policy` and the `iam-policy-*.json` resources). It also holds the AWS building blocks every AWS target shares: the VPC port (`VpcService`, the network types) with its EC2 adapter (`EC2VpcService`, `EC2SecurityGroupService`), `ClusterVpc` (a cluster's VPC for `up`), `VpcNetworks` (a VPC's network discovery and teardown), `IamRoleAdmin` (role create, attach and delete), `InstanceTypeReader`, `S3BucketAdmin` with its S3 adapter `S3BucketAdminClient` (`AWSClientFactory.createBucketAdmin` builds one from credentials) and `AccountBucketCreator` (creates and re-tags an account bucket; it puts no bucket policy, which the VM target's `AwsS3BucketService` adds), and `AwsCredentialSetup` (profile setup's credential prompts and STS check). Its packages keep their names. Its `testFixtures` hold `SdkBoundaryRules`, the ArchUnit SDK rules that `SdkBoundaryTest` runs here (with their controls) and in `target-aws`. Its `localStackFixtures` feature (`aws-common/src/localStackFixtures/`) holds `SharedLocalStack` (the JVM-wide LocalStack container, with `localStackObjectStore()` and `createBucket`), `LocalStackS3` (bucket and object helpers on it) and `LocalStackClients` (SDK clients on it), and `HostPortForwarderRule` (the ArchUnit rule every integration tier's `NoHostPortForwarderTest` runs); only the integration tiers depend on it.
- **`target-aws`** — the AWS deployment target. It depends on `aws-common` (as `api`, so `target-api` comes with it) and `compactor-lease` only, never on root. It holds `providers/aws`, `services/aws`, `services/bringup/aws`, the AWS Koin modules (`AwsClientsModule`, `AwsServicesModule`), SSM, the SSM resources, the EMR bootstrap resources, `AwsKeyName`, `OtelBootstrapResource`, `SshTransport`, `configuration/aws` (`AwsInitConfig`, `AwsInfrastructure` and its `ClusterState` accessors, `awsStateSerializers`, `AwsClusterDatastores` (the `ClusterDatastores` adapter: built-in Cassandra and the OpenSearch domain), and `AwsTargetPlugin`, listed in its `META-INF/services` file) and the AWS profile destination. With `aws-common` and the lease agent's S3 adapter, it is one of the modules that hold the AWS SDK. Its `testFixtures` hold the AWS test helpers, with the SDK as `testFixturesImplementation` only: `AwsTestModules` (the mocked AWS Koin bindings that root's `TestModules` loads, and `staticCredentialsModule`), `TestProfiles`, `TestContextFactory`, `FakeAccountCapacity`, and `AwsSdkStubs` (stubs and request readers over the mocked SDK clients, in project and plain Kotlin types). Root's tests get them through `testImplementation(testFixtures(project(":target-aws")))`. A second feature, `localStackFixtures` (`target-aws/src/localStackFixtures/`), holds `LocalStackAws` (`awsModule()` binding the AWS clients and adapters on the shared container, `compactorLeaseSource` and `keyPairNames`) and exposes `aws-common`'s `localStackFixtures` with `api`; only the integration tiers depend on it (`requireFeature("local-stack-fixtures")`), so a unit test that names them does not compile. Its own tests extend `AwsKoinTest`, and its SDK integration tests build clients with `LocalStackClients`.
- **`target-aws-eks`** — the AWS EKS deployment target, a preview (`complete = false`, `initAvailable = false`, `isVm = false`). It depends on `aws-common` (as `api`) only, never on root or `target-aws`. It holds `configuration/eks` (`AwsEksDestination`, `AwsEksLocation`, their serializers, `EksConstants`) and `services/aws/eks`: `AwsEksTargetPlugin`, listed in its `META-INF/services` file, and `AwsEksProfileSetupFlow`, the destination part of `profile setup` (region, credentials, STS check, account bucket), which its plugin's `setupModule()` binds. It has its own `SdkBoundaryTest` on the shared `SdkBoundaryRules`.
- **`compactor-lease`** — the account compactor's lease agent. It has no dependency on the root module. It holds the conditional-write port (`ConditionalObjects`, with the S3 adapter and an in-memory test fixture), the lease loop and the gate file. It is shadowed into `agents/compactor-lease.jar`, which `up` uploads to the control node; the `lease` container of the `account-compactor` pod runs it. `ConditionalObjects` is the only conditional-write port (`ObjectStore` has none); the lease agent and the S3 lease read in `target-aws` (`services.aws.S3CompactorLeaseSource`, behind the `CompactorLeaseSource` port that root's `CompactorLeaseReader` is built on) use it directly. See [`compactor-lease/CLAUDE.md`](compactor-lease/CLAUDE.md).

**Build rules for every module** come from one convention plugin, `easydblab.kotlin-module`, in the `build-logic/` included build (`build-logic/src/main/kotlin/`). There is no `subprojects {}` or `allprojects {}` block. A new module applies the plugin and gets:
- Java 21 bytecode from any JDK 21 or newer, and warnings as errors.
- The two test tiers: `src/test` (unit, no Docker) and `src/integrationTest` (TestContainers, mock servers, real sockets). `check` runs both. `checkRunsIntegrationTests` (in each module) and `everyModuleChecksIntegrationTests` (root) fail `check` when a module's `check` does not run its `integrationTest`.
- ktlint, and detekt with `config/detekt/detekt.yml` and no baseline. A module that sets a baseline fails detekt. Detekt is off on a JDK newer than 22.
- Kover, with a floor the module must set in `moduleCoverage { lineFloor; branchFloor }`. `check` runs `koverVerify`, which fails below the floor. Root aggregates every module's coverage (`kover(project(...))`), and its floor applies to that aggregate.
- The build's one Docker lock: every `integrationTest` task, and every Docker-backed script test in root (registered with `dockerExec`, never `tasks.register<Exec>`), `usesService` the `DockerTestService` (`maxParallelUsages = 1`), so with `org.gradle.parallel=true` no two of them run at once.

A plugin a module applies by id (`easydblab.kotlin-serialization` for kotlinx.serialization) comes from `build-logic`, which reads its version from `gradle/libs.versions.toml`.

The example Spark jobs (bulk writers + connector read/write) live in a separate
repository, **`../spark-examples`**. They were decoupled because they depend on
locally-built Cassandra Analytics SNAPSHOTs and don't belong in the CLI build. The
`spark` CLI commands (EMR provisioning + job submission) remain in this repo.

### Layer Responsibilities

- **Listeners** consume events: `ConsoleEventListener` (stdout/stderr), `RedisEventListener` (pub/sub, optional, best effort after startup). `metrics stream` publishes `Metrics.Sample` straight to Redis, not through the bus.

**Commands (`commands/`)**: Lightweight PicoCLI execution units. Commands are thin wrappers that:
- Parse CLI arguments and options
- Delegate to service layers for actual work
- Handle user-facing output via `outputHandler`
- Should contain minimal business logic

See [`commands/CLAUDE.md`](src/main/kotlin/com/rustyrazorblade/easydblab/commands/CLAUDE.md) for detailed command patterns.

**Services (`services/`, `providers/`)**: Business logic layer that:
- Interacts with Kubernetes clusters
- Calls cloud provider APIs (AWS EC2, S3, IAM, etc.)
- Manages filesystem operations
- Contains the actual implementation logic

See [`providers/CLAUDE.md`](src/main/kotlin/com/rustyrazorblade/easydblab/providers/CLAUDE.md) for AWS/SSH/Docker patterns and retry logic.

**Kernel (`kernel/`)**: The few types shared by commands, services and providers:

- `PicoCommand`: the interface `services/CommandExecutor` dispatches on and every command implements.
- `CommandFailedException`.
- The provider error contract: `ProviderErrorHandler`, `ErrorDescription` and `ProviderErrorKind`.
- `Throwable.causeChain()`: the cycle-safe cause walk that the reporter and the handlers share.
- `ResourceManager`: the resource lifecycle port that commands, services and the proxy share. `DefaultResourceManager` stays in `services/`.
- `kernel/retry`: the provider-neutral resilience4j policies (`RetryPolicies`) and the only polls: the core `pollUntil` and its wrappers `pollUntilDeadlineFailFast` and `pollUntilDeadlineRetryFailures` (a deadline alone; the name states whether a failed look ends the poll or is looked at again), `pollUntilWithin` (a timeout), and `pollUntilOrThrow`, which throws `PollTimeoutException` when the wait times out. An interrupted wait is an `InterruptedException` with the flag set. The poll config is `internal`, so no caller outside `target-api` builds a poll by hand. Prometheus text is read with root's `common/PrometheusText`, the one parser of that format.

Keeping them here is what stops `commands/`, `services/` and `providers/` from depending on each other. Add a type to `kernel/` only when more than one of those layers needs it, and keep it free of dependencies on any of them and on `exceptions/`. The AWS retry policies and the AWS wait (`providers.aws.RetryUtil`, `pollUntilOrTimeout`) are for the AWS adapter only; `architecture/PackageBoundaryTest` enforces both rules.

**Common (`common/`)**: Neutral helpers shared by every layer (`Constants`, `Version`, `Context`, the startup profile choice, redaction, shell quoting, workspace path resolution, `Throwable` helpers, atomic writes, `PackagedExecutable`). It depends on none of `commands`, `services`, `providers`, `configuration` or `proxy`. The root package is the composition root and holds only `Main`, `CliRun`, `CommandLineParser`, `ParserStartup` and `StartupRedisCheck`; no class outside it imports a root-package type. `architecture/PackageBoundaryTest` enforces both.

**Cloud SDK boundary**: AWS SDK types (`software.amazon.awssdk..`) appear only in `providers/aws` and `services/aws`, in `aws-common`, `target-aws` and `target-aws-eks` (and the lease agent's `compactorlease/aws`): not in an import, a signature, an inferred type, a class literal, or a `catch` clause. A second cloud (GCP, Azure) would otherwise have to untangle them. The compiler enforces this for root (no SDK on its classpaths), and `architecture/SdkBoundaryTest` (ArchUnit, on the shared `SdkBoundaryRules`) enforces it with no allowlist: in `aws-common` over its own main classes, with the controls, and in `target-aws` over the main classes of `target-api`, `aws-common`, `target-aws` and `compactor-lease` (root and `target-api` hold no SDK, so the compiler refuses one there). `architecture/PackageBoundaryTest` enforces that `providers..` does not depend on `services..` and `configuration..` does not depend on `providers..`, and `proxy..` does not depend on `services..`, and `profiling..` does not depend on `configuration..`, and `commands..` does not depend on `di..`, and `configuration..` does not depend on `commands..`, and `events..` depends only on `events..`, `common..` and `kernel..` (an allowlist, so a new adapter package is caught), and `configuration..` does not depend on `services..`, and `containers..` does not depend on `commands..`, `services..` or `providers..`, and `services..` does not depend on `server..`, and the top-level packages (the root package counted as its own slice) form no cycle, with no allowlist. To use an SDK concept elsewhere, put a project-owned type in front of it (`SparkJobState`, `OpenSearchService.lookupDomain`, `AMIService.deleteWithSnapshots`) or classify the failure in the provider's `ProviderErrorHandler`.

### Server & REPL

Three commands run as long-lived processes instead of the typical run-and-exit pattern (`metrics stream` is the third: it publishes chosen metrics to Redis every 5 seconds until the first Ctrl-C or SIGTERM, which exits 0; see `services/metrics/`):
- **`Server`** — starts the REST status server (Ktor): `/status`, `/stress/status`, `/swagger`, with the background status cache. See [`server/CLAUDE.md`](src/main/kotlin/com/rustyrazorblade/easydblab/server/CLAUDE.md).
- **`Repl`** — starts an interactive REPL to reduce typing for repeated commands.

### Dependency Injection

Use **Koin** for dependency injection throughout the codebase:
- Services are registered in Koin modules (`AwsClientsModule.kt` for the SDK clients, credentials and error handler, `AwsServicesModule.kt` for the `services/aws` classes, both in `target-aws`, `ServicesModule.kt`, `KubernetesModule.kt`, etc.)
- Commands receive dependencies via Koin injection
- Tests use `BaseKoinTest` which provides mocked dependencies

### Design Principles

Follow **SOLID principles**.

### Testing Approach

Practice **reasonable TDD**:
- Write tests for non-trivial code with meaningful behavior
- Skip trivial tests on simple configs, small wrappers, and data classes
- Review tests after writing to evaluate test quality
- Focus on testing behavior, not implementation details

**No mock-echo tests.** Every test must verify real logic. These patterns are banned:
- Tests that only verify a mock was called with the same values that were set up — this proves nothing
- Tests that assert default field values (e.g., `assertThat(command.field).isNull()`) — the compiler already guarantees defaults
- Tests that verify a method was called but don't assert anything about the outcome or transformation
- Tests where removing the code under test wouldn't cause the test to fail because the mock does all the work
- Tests that assert static help or usage text (picocli `usageMessage`, command descriptions, `--help` output). This is a standing rule; a review finding asking for such a test is dropped, not fixed.

A good test exercises a code path where the system under test makes a decision, transforms data, or could fail in a meaningful way.

See [`src/test/.../CLAUDE.md`](src/test/kotlin/com/rustyrazorblade/easydblab/CLAUDE.md) for test patterns, BaseKoinTest usage, and custom assertions. See also [docs/development/testing.md](docs/development/testing.md) for comprehensive testing guidelines.

**Never mock `TemplateService`** — always use the real instance in tests. It only reads classpath resources and does string substitution with no external side effects.

## Development Rules

### Code Style

- Do not use wildcard imports.
- **Always add class-level KDoc comments.** Every class, object, and interface must have a doc comment explaining what it is and why it exists — not just what it does mechanically.
- **Never use positional CLI parameters (`@CommandLine.Parameters`) for kit install args.** Kit args (declared in `kit.yaml`) must be named options (`@CommandLine.Option`) because they are passed through to kit scripts as environment variables — positional args break that pipeline. Regular commands (e.g. `kit info <name>`, `cassandra use <version>`) may use `@Parameters` where a single positional argument improves UX.
- Always ensure files end with a newline.
- Use AssertJ assertions, not JUnit assertions.
- For serialization, use kotlinx.serialization, not Jackson. Jackson usage in this codebase is deprecated.
- Constants and magic numbers should be stored in `com.rustyrazorblade.easydblab.common.Constants`.
- When outputting multiple lines to the console via `println()`, use a multiline string block instead of multiple `println()` calls. When using events, a single event with structured fields is always preferred over multiple events.
- When making changes, use the detekt plugin to determine if there are any code quality regressions.
- **Fix detekt findings with code, never with `@Suppress`, a threshold change, or a baseline entry.**
- **A custom Kotlin lexer or source-text scanner is banned.**  Enforce boundaries with the project structure (modules, source sets, and what is on each classpath, so the compiler refuses a wrong reference) and with ArchUnit.  When review findings add syntax edge cases to a source check, replace the check; do not handle the edge cases.
- **Passing an array or a list to a Java vararg (SpreadOperator):** use the API's `List` overload when it has one (docker-java's `CreateContainerCmd.withEnv(List<String>)`). Otherwise, call it through a function reference typed with an array parameter (`executeArgv` in `CommandLineParser`, `execArgv` in `DefaultK8sPodOperations`). The compiled adapter hands the array to the Java method as is, where `f(*array)` makes a second copy of it. That extra copy is what SpreadOperator reports, so the reference is a fix and not a way around the rule. Building the array (`list.toTypedArray()`) is still a copy; the reference only drops the spread's.
- **Prefer composition when it fits.** When a class grows too many responsibilities or functions, split it into small single-purpose classes and compose them, instead of one large class.
- **Use the builder pattern instead of a long constructor.** When a class needs many constructor fields, give it a builder rather than a long parameter list.

### Architecture

- Use resilience4j for retry logic instead of custom retry loops. See [`providers/CLAUDE.md`](src/main/kotlin/com/rustyrazorblade/easydblab/providers/CLAUDE.md) for the retry policy factories (`kernel/retry` for neutral code, `providers/aws/RetryUtil` for AWS calls). resilience4j's plain `decorateRunnable`/`decorateSupplier` never see a checked exception (`SshException`, OkHttp's `IOException`, `ProcessBuilder.start()`), so a body that can throw one uses the checked decorators with a predicate that names what is transient; never retry an `InterruptedException` (see "Checked Exceptions Need The Checked Decorators" there).
- NEVER build YAML with strings in Kotlin. If you are building a config in memory to execute with K8s, use fabric8. If it's something that needs to be written to disk, use kotlinx.serialization with data classes. ALWAYS prefer typed objects over big strings.
- Write new K8s configuration using fabric8. If there are configuration files, store them as a resource and load them with the TemplateService.
- If you need to modify a K8s configuration, ask if you should migrate it to the new fabric8 based configs in `src/main/kotlin/com/rustyrazorblade/easydblab/configuration/`.
- Check if the codebase already has a way of accomplishing something before writing new code.
- When migrating code, it is not necessary to maintain backwards compatibility. Clusters are ephemeral — there are no long-lived deployments that need a migration path.
- Fail fast is usually preferred.
- **Never disable functionality as a solution.** If something isn't working, fix the root cause. Adding flags to skip features, making things optional, or suggesting users disable components is not an acceptable solution. When there's a port conflict, assign a different port — don't disable the service. When a feature crashes, fix the crash — don't remove the feature. "Disable it" is never the answer.
- **Never add memory limiters to OTel collectors or other observability components.** The `memory_limiter` processor causes data to be refused and dropped under load. The nodes have enough memory — let them use it.
- **Configuration problems require configuration fixes.** If a service can't connect to a dependency, the fix is to provide the correct endpoint/credentials, not to make the dependency optional.
- **`RemoteOperationsService` runs node commands on AWS hosts** (filesystem, systemd, node configuration) and the `cilium` CLI. Every helm and kubectl call (kits, services, and Cilium's release probe and inspection) goes through `ClusterTooling`: `SshClusterTooling` runs them on the control node with `KUBECONFIG=${Constants.K3s.REMOTE_KUBECONFIG}`. Never call `ProcessBuilder` for helm or kubectl; the tools are not installed on the developer's machine.
- **Kit shell scripts that create K8s pods must use unique timestamp-based names** — use `pod-name-$(date +%s)` and label every pod with `easydblab/kit=${KIT_NAME}` and `easydblab/role=<role>`. Fixed pod names cause stale-pod conflicts after natural completion (the completed pod persists in K8s indefinitely). Cleanup in `stop.sh` must delete by label selector (`-l "easydblab/kit=...,easydblab/role=..."`) not by name. See `kits/sysbench/bin/` for the reference implementation.

### Testing

- All tests should pass before committing.
- Always add tests to new non-trivial code.
- Tests should extend BaseKoinTest to use Koin DI.
- Always use @TempDir for temporary directories in tests - JUnit handles lifecycle automatically.
- Include testing when planning. The suite is split into two tiers: `./gradlew test` runs the fast unit tier (no Docker, `src/test/`), and `./gradlew integrationTest` runs the slow tier (TestContainers/Docker, `src/integrationTest/`). `./gradlew check` runs both. Any test that uses TestContainers, the Fabric8 kubernetes-server-mock, okhttp MockWebServer, or a fixed-port socket belongs in `src/integrationTest/` — those dependencies are scoped to `integrationTestImplementation` only and will not compile under `src/test/`.
- CRITICAL: Tests must pass, both in CI and on my local. It is UNACCEPTABLE to ignore failing tests or wave them off as environment-specific.
- When running Gradle tests, run them in a subagent. Never attribute a test containers failure as a pre-existing problem. Raise it to my attention, I may need to restart docker.
- **Minimal mocking.** Only mock what you must:
  - Mock external services with real side effects (AWS API calls that spin up instances, send emails, etc.)
  - Mock dependencies to simulate specific failure modes you need to test
  - **Prefer TestContainers** over mocks for anything that interacts with external state (databases, Redis, K8s). TestContainers give more predictable results and increase real code coverage.
  - Do NOT mock classes that have no side effects (e.g., `TemplateService`, data transformations, pure functions) — use the real implementation.
- **Mocking `RemoteOperationsService` is appropriate for the code that executes remote CLI tools**: `SshClusterTooling` (helm, kubectl) and `CiliumService`'s `cilium install` / `cilium upgrade`. These tools run on the control node via SSH — there is no local binary to run. Verify the correct command string is passed via `argumentCaptor`. See `SshClusterToolingTest` and `CiliumServiceTest` for the pattern. Services that drive helm and kubectl (`HelmService`, `KubectlService`, `CiliumInspectionService`) are tested with a recording `ClusterTooling` fake (`RecordingClusterTooling`) that asserts on the argument lists they build; they do not mock `RemoteOperationsService`.
- **Never mock `K8sService` or `RemoteOperationsService` to test K8s manifest application.** Use K3s TestContainers so the resources are actually applied to a real cluster. See `K8sServiceIntegrationTest` for the pattern.

### Workflow & Planning

- ABSOLUTE RULE: Never try to commit without explicit instruction to do so.
- ABSOLUTE RULE: NEVER attribute commit messages to Claude.
- ABSOLUTE RULE: When posting a plan to github, do not include 'Test plan' section.
- When planning, iterate with me. Ask questions. Don't automatically add features I didn't ask for. Ask if I want them first.
- Include updates to the documentation as part of planning.
- When making changes, keep CLAUDE.md and subdirectory CLAUDE.md files up to date if the change affects architecture, file locations, or patterns described in them.
- If this document needs to be updated in order to provide more context for future work, do it.
- When describing directory structure, use normal lists. Don't draw them, I don't find them useful.
- Do not use remote docker-compose commands, use docker compose, the subcommand version.

### Workflow

**Read [`WORKFLOW.md`](WORKFLOW.md) before you start, delegate, test, review, or merge any issue.** It holds the owner's rules for:

- The lead and issue-agent roles, state files, status reports, and the work queue.
- Issue labels: lifecycle, priority, `agent:active`, `blocked`, `requires-aws`, `requires-ami-bake`.
- Agent and model choice, test tiers and local gates, real AWS tests, AMI bakes.
- Planning new work: every feature gets an Opus plan (architecture plan, test plan with controls, task list), a four-reviewer plan panel with up to 3 refinement rounds, and owner approval before any code.
- The five-lens review, CI, and the merge-on-green rule.

### Lab Test Plans

Lab test plans created with `/easy-db-lab:plan` are stored in `test-plans/` in the worktree root. Name them descriptively (e.g. `cassandra-5.0-validation-3node.md`). When the `/easy-db-lab:run` skill writes or references `plan.md`, use `test-plans/<descriptive-name>.md` instead.

Test plans are executed exclusively via `easy-db-lab.*` plugin skills — **never via `bin/test` or the `run-test` skill**:
- `/easy-db-lab:plan` — create a new plan
- `/easy-db-lab:run test-plans/<name>.md` — execute a plan

When using the `/easy-db-lab:plan` skill, use `bin/easy-db-lab` in the project directory.

### Cluster Workspace Directories

**CRITICAL:** Every test run must have its own workspace directory under `clusters/`. All `easy-db-lab` commands — `init`, `up`, `cassandra`, `presto`, `down`, everything — must be run from inside that directory. The tool writes `state.json`, `env.sh`, `sshConfig`, `kubeconfig`, and config files into the current directory. Running from the wrong directory will corrupt state or silently target the wrong cluster.

**The `/easy-db-lab:run` skill creates the workspace** — the directory, an `easy-db-lab` wrapper that
`cd`s into it, and the lab-report scaffold — before it executes any plan step. Test plans must **not**
create the workspace themselves. A plan's first step is provisioning (`init ... --up`); everything
after it uses `$EDB`, which `run` sets:

```bash
$EDB init ...
$EDB cassandra start
$EDB down --auto-approve
```

For multi-DC plans `run` creates one wrapper per DC and sets `$EDB_DC1`, `$EDB_DC2`, and so on.

Plans are executed exclusively through the plugin skills (see **Lab Test Plans** above), so there is
no supported path where a plan scaffolds its own workspace.

## Development Setup

### Java Version Management (SDKMAN)

The project uses **Java 21** (Temurin) as the default — managed via SDKMAN. The build is
JDK-version-flexible: it compiles with whatever JDK is installed (21 or newer, e.g. 25) and
always targets Java 21 bytecode (`jvmTarget`/`release = 21`, no fixed `jvmToolchain`), so
artifacts still run on older JVMs. Java 21 remains the recommended local default.

**Caveat — static analysis needs JDK 21:** `detekt` 1.23.8 (the last stable release) cannot
run under a JDK 25 runtime, so `./gradlew detekt` and the full `./gradlew check` must be run
on JDK 21. Compiling, running, and testing the app all work on JDK 25. CI runs `check` on
JDK 21. Upgrading detekt to the JDK-25-capable 2.0.x line is a separate migration (new
`dev.detekt` coordinate, K2 engine, baseline regeneration).

### Example Spark Jobs

The example Spark jobs (bulk writers + connector read/write) have moved to their own
repository: **`../spark-examples`**. Build, test, and the Cassandra Analytics dependency
all live there now — this repo no longer builds analytics or requires a second JDK. The
`spark` CLI commands here (EMR provisioning, `spark submit`, status/logs) submit a
pre-built job jar to EMR; build that jar in `../spark-examples` and point `spark submit`
at it.

### Pre-commit Hook Installation

Install the ktlint pre-commit hook to automatically check code style before commits:

```bash
./gradlew addKtlintCheckGitPreCommitHook
```

**Important**: Pre-commit hooks are stored in `.git/hooks/` which is local-only and not tracked by Git. Each developer must run this command individually to install the hook on their machine.

The hook automatically runs `ktlintCheck` on staged Kotlin files before each commit, preventing style violations from being committed.

### Configuration Cache

The project uses Gradle configuration cache for faster builds, enabled via `gradle.properties`:
- `org.gradle.configuration-cache=true` - Enables configuration caching
- `org.gradle.caching=true` - Enables build caching

A build that uses it ends with `Configuration cache entry stored.` or `... reused.` A task action
must not reach `project` (e.g. the script-level `copy {}` in a `doLast`) — Gradle rejects the
cache entry. The Jib plugin's `jib`/`jibDockerBuild` tasks declare themselves incompatible, so a
build that runs them discards the entry and runs uncached; every other task caches.

**When to clear the cache**:
- After modifying `.editorconfig` or ktlint rules
- After changing Gradle plugins or build scripts
- When encountering unexpected build behavior

```bash
# Clear configuration cache
rm -rf .gradle/configuration-cache

# Or clean everything
./gradlew clean
```

**Why this matters**: If you modify `.editorconfig` (which configures ktlint rules), the configuration cache may prevent ktlint from seeing the new rules. This can cause local builds to pass while CI fails with style violations.

### Local Validation

**Note**: `ktlintFormat` auto-fixes many violations but can't fix all issues (e.g., line length). Always run `ktlintCheck` after formatting to catch remaining issues.

## Documentation & Specifications

User documentation is in `docs/` (mdbook format). When making user-facing changes, make sure the docs for that feature are up to date.

This project relies on **OpenSpec** to maintain product specifications. Specs live in `openspec/specs/` and are managed via the OpenSpec workflow (skills: `openspec-propose`, `openspec-explore`, `openspec-apply-change`, `openspec-archive-change`). **Specs are the source of truth for product decisions.** Before making any change, check relevant specs to ensure the change does not conflict. If a conflict is found, notify the user before proceeding — do not silently override the spec. If a change requires updating a spec, plan the spec update before moving on to implementation.

After running `openspec-apply-change`, use the `simplify` skill to review and improve the code quality of the changes.

If I refer to Kubernetes configs or k8 configs, I am referring to these: `src/main/resources/com/rustyrazorblade/easydblab/commands/k8s/` by default.

## Observability

The cluster runs a full observability stack on the control node. When modifying any part of this stack, keep the related K8s manifests, Kotlin services, and user docs in sync.

The full reference (CNI scrapes, collectors, backends, the `down` tail flush, the account compactor, tenants, Grafana services, dashboard deploy commands) is the `observability-stack` skill in `.claude/skills/observability-stack/`. Load it before changing or debugging the stack.

Traces are read through `TraceQueryService` (the port, in `target-api`; the Tempo adapter is in `services/tracing/tempo/`), and span counts through `SpanMetricsReader` (`services/tracing/`; the Mimir implementation is `services/tracing/mimir/MimirSpanMetricsReader`, built on `PromQl.windowCount`), as logs are read through `LokiQueryService`.

Profiles are read through `ProfileQueryService` (the port, in `target-api`; the Pyroscope adapter is in `services/profilereads/pyroscope/`). `BackendCall` (`services/`, beside `ObservabilityHttp`) classifies every backend read (unreachable, timed out, error status, bad response). **Profiling reads only Pyroscope's query API on the control node, never the nodes**: no JFR file, no `cassandra profile fetch`, no SSH command, no file copy, no object store read. `architecture/ProfilingReadBoundaryTest` (ArchUnit) holds it over `commands.profiling..` and `services.profilereads..`.

**Always use the `dashboard-editor` agent for any dashboard change** — editing a panel query, fixing a wrong-looking graph, changing units, adding a panel or a dashboard. The agent enforces the full edit → deploy → read-back-from-Grafana sequence, and knows the metric traps (notably that CPU queries on `system_cpu_time_seconds_total` must not depend on its opt-in per-core label, whose absence made four dashboards render CPU at -190%). See [`dashboards/CLAUDE.md`](dashboards/CLAUDE.md).

## Subdirectory Documentation

Detailed patterns live in package-level CLAUDE.md files:
- [`events/CLAUDE.md`](src/main/kotlin/com/rustyrazorblade/easydblab/events/CLAUDE.md) — Event bus, event hierarchy, adding new events, serialization
- [`commands/CLAUDE.md`](src/main/kotlin/com/rustyrazorblade/easydblab/commands/CLAUDE.md) — command patterns, available services
- [`services/CLAUDE.md`](src/main/kotlin/com/rustyrazorblade/easydblab/services/CLAUDE.md) — SystemD service management, and the per-node bring-up `up` runs (`services/bringup/`)
- [`services/aws/CLAUDE.md`](target-aws/src/main/kotlin/com/rustyrazorblade/easydblab/services/aws/CLAUDE.md) — AWS service classes (AMI, EC2, EMR, OpenSearch, S3)
- [`providers/CLAUDE.md`](src/main/kotlin/com/rustyrazorblade/easydblab/providers/CLAUDE.md) — SSH/Docker patterns, retry logic, and the AWS SDK wrappers (in `aws-common` and `target-aws`)
- [`configuration/CLAUDE.md`](src/main/kotlin/com/rustyrazorblade/easydblab/configuration/CLAUDE.md) — cluster state, templates, K8s manifest builders, observability stack details
- [`server/CLAUDE.md`](src/main/kotlin/com/rustyrazorblade/easydblab/server/CLAUDE.md) — The REST status server and status cache
- [`kubernetes/CLAUDE.md`](src/main/kotlin/com/rustyrazorblade/easydblab/kubernetes/CLAUDE.md) — K8s client patterns
- [`src/test/.../CLAUDE.md`](src/test/kotlin/com/rustyrazorblade/easydblab/CLAUDE.md) — test infrastructure
