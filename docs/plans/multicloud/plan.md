# Multi-cloud plan: profiles pick the destination, one Gradle module per deployment type

Revision 3 (final, after the second review-panel round), 2026-11-22.  Base: `main` at
`788fff517`.  Paths are relative to `src/main/kotlin/com/rustyrazorblade/easydblab/` unless they start
with a top-level directory.  Parts in this directory: [`leaks.md`](leaks.md) (both leak directions),
[`test-moves.md`](test-moves.md) (the test inventory), [`phases.md`](phases.md) (phases 1-9),
[`issues.md`](issues.md) (issue map, earlier-branch reference) and
[`owner-decisions.md`](owner-decisions.md).  Start at [`README.md`](README.md) for the order and status.
The Phase 1 OpenSpec change is archived at `openspec/changes/archive/2026-11-27-profile-destinations/`
(merged in #1259).

## 1. Ground truth on main today

- A profile is `~/.easy-db-lab/profiles/<name>/settings.yaml`, a flat Jackson `User`
  (`configuration/User.kt:14-33`) with AWS fields only.  `UserConfigProvider.isSetup()` is
  `userConfigFile.exists()` (`UserConfigProvider.kt:45`).  `Context.kt:51` takes the name from
  `EASY_DB_LAB_PROFILE`; `EASY_DB_LAB_USER_DIR` (`Constants.kt:457`, `Utils.kt:10`) moves the root.
- `@RequireProfileSetup` is on 74 command classes.  `CommandExecutor.kt:248` runs setup when the
  profile is not set up.  `Version`, `Help`, `Clean` and the `profile` group need no target.
- `ClusterState` (`configuration/ClusterState.kt:285`) is Jackson (`ClusterStateManager.kt:51`), and
  imports `commands.Init` (for `InitConfig.fromInit`) and `services.TailSignal` (`:4-5`).  `InitConfig`
  (`:182-210`) holds AWS fields (`ami`, `ebs*`, `sparkReleaseLabel`, `opensearchInstanceType`) and a
  `region` defaulting to `"us-west-2"` (`:186`).  Jackson also writes the getter keys `allInstanceIds`,
  `controlHost`, `isInfrastructureUp` and `isRunningCassandra` (`:338-441`).
- `TemplateService` falls back to the profile's region (`TemplateService.kt:33`).
- `AwsS3BucketService.ensureAccountBucket(user)` (`services/aws/AwsS3BucketService.kt:68-97`) is
  idempotent only because it mutates the shared `User` singleton.  Every other bucket and key reader
  (`Packer.kt:86,162`, `AwsServicesModule.kt:188-189`, `CompactorStatus.kt:29`,
  `ClusterProvisioningService.kt:84`, `SparkInit.kt:105`) sees new values only through that alias.
- Gradle: `settings.gradle` includes `core` and `compactor-lease`.  `build.gradle.kts:199` puts the
  AWS SDK on root.  Kover is root-only; `org.gradle.parallel` is unset.  Homebrew ships `distTar`: one
  jar per module and dependency in `lib/`, named by the start script.
- Tests: 69 test files import the AWS SDK (49 unit, 20 integration); [`leaks.md`](leaks.md) lists each.
- AWS events are sub-interfaces of the sealed `Event` (`events/Event.kt:27`); they hold no SDK types.
- Observability configs hard-code an S3 backend (`mimir.yaml:42`, `loki.yaml:33`, `tempo.yaml:100`,
  `pyroscope/config.yaml:14`, `compactor/tempo-backend.yaml`).  YACE and the documents SigV4 proxy are
  AWS-only components.

## 2. Target model

**Two records, two lifetimes.**  The profile holds one destination: where clusters go, and the
credentials to reach it.  `state.json` holds the `Target` that `init` recorded from the profile.
Commands after `init` read the target from `state.json`, still load the profile for credentials, and
`@RequireProfileSetup` applies on every target.  No flag picks or overrides either.

**One location per destination.**
- `interface Location` (open, polymorphic): what identifies the destination, nothing secret, nothing
  per-cluster.  `AwsLocation(region)`; `KubernetesLocation(context, namespacePrefix = "edl")`;
  `AwsEksLocation(region)`; `GcpLocation(project, region, zone)`; `AzureLocation(subscriptionId, location)`.
- `interface Destination { val location: Location }` (open, polymorphic).  Each variant adds its
  credentials and account settings: `AwsDestination(location, credentials, keyName, accountBucket,
  sshTransport)`.
- `data class Target(profile: String, location: Location, infrastructure: Infrastructure? = null)`,
  one concrete class.  `interface Infrastructure` (open, polymorphic) holds what `up` created:
  `AwsInfrastructure` (VPC ids, `vpcSupplied`, EMR, OpenSearch); `KubernetesInfrastructure(namespace,
  labelledNodes, probe)`; `AwsEksInfrastructure(clusterName, nodeGroup, namespace, ...)`.
- **Per-cluster names live in the infrastructure, never the location.**  `up` on a Kubernetes target
  creates `<namespacePrefix>-<clusterId>` and records it once; `down` deletes only that namespace.
  Two workspaces on one profile never share a namespace.  The same holds for the EKS cluster name.
- **Region stored once.**  From 4b, `target.location` is the only region field.  `InitConfig.region`
  and `InfrastructureState.region` are removed from the model and read only by the legacy read.
- **Workspace/profile check:** `profile name == target.profile && profile.destination.location ==
  target.location`.  Equality on the open `Location` is pinned by a contract case per module.
- **Open init config.**  `InitConfig` keeps the neutral fields (node counts, instance names, tags,
  tenant).  `interface TargetInitConfig` (open, polymorphic) holds the rest: `AwsInitConfig` has the
  EBS, AMI, Spark and OpenSearch fields.  `InitConfig.fromInit` moves into `Init` (Phase 2).

**Why open interfaces, not sealed (M1).**  A sealed type puts every subtype in one module, which would
force `AwsInfrastructure` into the neutral module.  Each target module ships a `SerializersModule`
registering its `Location`, `Destination`, `Infrastructure` and `TargetInitConfig` subclasses under
the `type` discriminator.  A file naming an unregistered type fails with "unknown destination type
`<type>`".  Core never branches on a variant (`TargetBranchingTest`).

**Unknown type in a workspace.**  Target-less commands (`clean`, `version`, `help`, `profile *`)
never decode `state.json`'s `target`, so an unknown type cannot block them.  Every other command
fails naming the type.

**Legacy `state.json`** (no `target`; written before 4b).  The legacy read lives in root and is
written in 4b, while root still has `implementation(:target-aws)`: it returns
`Target(profile = <active>, location = AwsLocation(region))`, where the region is `initConfig.region`,
or `infrastructure.region` when `initConfig` is null (`initConfig.region` always has a value), else the
read fails naming the file.  It never falls back to the profile and never writes; the next save
records the target.  It is deleted in the last Phase 5 PR, when root goes `runtimeOnly`: clusters are
ephemeral, so no pre-4b workspace is alive by then.  No seam, no plugin hook.

**Resolution into Koin.**  Until Phase 5 there is one target, and root imports the AWS Koin module.
From Phase 5 each target module ships one `TargetPlugin`, found with `java.util.ServiceLoader`:
`type`, `SerializersModule`, `ProviderErrorHandler`, `ProfileSetupFlow`, `commands`, `initMixins`,
`statusSections`, `complete`, `features: Set<TargetFeature>`, and `module(target): Module`.
- `CommandExecutor` resolves the target after the profile check: from `state.json` in a workspace,
  else from the active profile's destination.  It loads `plugin.module(target)` and unloads the
  previous one, so an `init` in the REPL or the server takes effect on the next command.
- `profile setup` for a new profile has no destination yet: it lists the enabled plugins, and after
  the pick loads that plugin's `setupModule()` and runs its `ProfileSetupFlow`.
- All plugins' serializers and error handlers are bound at startup, so D5 holds.
- The plugin lookup by `type` is the only branch on a target kind in core (`TargetBranchingTest`).
- **Commands.**  A plugin's `commands` are registered only when the resolved target is that plugin's
  (AWS: `spark`, `opensearch`, `aws`, image builds; outside a workspace, the active profile's).
  `@RequiresTargetFeature` is only for capabilities that span targets: `NODE_SSH` and `VM_IMAGE_DB`.
- **D16 and the operator.**  A VM-image database (Cassandra on the AMI) runs over SSH on VM targets
  (aws, gcp, azure) only; on `k8s` and `aws-eks` those commands are refused as an unavailable
  `VM_IMAGE_DB` feature.  A database on a container target is a kit.  The later Cassandra operator
  arrives as a kit too.  Nothing in `:target-api` ties "Cassandra" to the VM image: `ServerType`,
  kits and the feature set are database-neutral.

## 3. Module layout

**Final layout (after Phase 5).**
- `:target-api`, the one neutral module (M2).  It holds:
  - events and `EventBus`, neutral `Constants` (the AWS, EMR, S3, SSM, OpenSearch and Packer objects
    and the SDK package names move to `:target-aws`), the `kernel` package, neutral retry factories,
    `output/NodeOutput`, `AtomicFileWrite`, the `runCatching*` and quoting helpers, `Context`,
    `PackagedExecutable`, `Docker`/`docker/ContainerExecutor`/`DockerException`, `network/*`,
    `ExternalIpService`, the neutral exceptions;
  - the cluster model (`ClusterState`, neutral `InitConfig`, `TargetInitConfig`, `ServerType`,
    `ClusterHost`), `ClusterStateManager`, `TemplateService`;
  - the profile model (`Profile`, `Destination`, `Location`), `ProfileStore`, `Target`, `Infrastructure`;
  - ports: `ObjectStore` (narrowed), `ClusterStoragePath`, `SshRoute`, `RemoteOperationsService`,
    `LokiQueryService`, `SparkService`, the bring-up ports (`InstanceFleet`, `InstanceTracker`,
    `LaunchSink`, `BringUpPortSet`, `Ticker`, `InstanceWatch`, `ClusterStateWriter`), and from Phase 5
    `TargetPlugin`, `ProfileSetupFlow`, `ClusterLauncher`, `ClusterTeardown`, `ClusterRecovery`,
    `AccountStore`, `StorageBackend`;
  - the command base for target modules (from 5c): `PicoBaseCommand`, the `CommandExecutor`
    interface, `annotations/*`, the neutral `commands/mixins/*` and `commands/converters/*`.
- **Events (M3, resolved).**  The neutral domains stay sealed in `Event`.  `Event` gains one open
  sub-interface, `Event.Provider`; each plugin registers its provider event classes in its
  `SerializersModule`.  The AWS domains (`Ec2`, `Emr`, `OpenSearch`, `AwsSetup`, `Ami`) move to
  `:target-aws` in 5c as `Event.Provider` subtypes.  `EventSerializationTest` keeps walking the sealed
  neutral tree and adds a walk of each plugin's registered provider classes.
- **Provider-name check** (3a): a build check fails when a class in `:target-api` has `Aws`, `Ec2`,
  `Emr`, `S3`, `Ssm`, `Gcp`, `Azure` or `Eks` in its name or package (control: add `AwsThing`).
- `:aws-common` (5a-i): AWS credentials, `AWSClientFactory`, STS identity, `AwsErrorHandler`, the S3
  `ObjectStore` adapter and the S3 `StorageBackend` values.  A library: no `TargetPlugin`.
- `:target-aws`: EC2, AMI, VPC, SSM (`SshTransport`, the SSM route), key pairs, EMR, OpenSearch,
  Spark, `Ec2InstanceFleet`, the AWS launcher, teardown and recovery, the AWS setup flow (it owns the
  image build), the image pipeline (`Packer*`, `BuilderCleaner`, `BuildSite(s)`, `BuildImage`,
  `BuildBaseImage`, `BuildCassandraImage`, `packer/`), the AWS-only commands and `init`/`down`
  mixins, `OtelBootstrapResource`, the declared AWS component set (`yace`, `sigv4-proxy`; their builders stay in root), the SigV4 proxy values, `iam-policy-*.json`, `ssm/`.
- `:target-kubernetes` (5a-ii): the setup flow, the namespace teardown and recovery,
  `LocalClusterTooling`, port-forward access, the Kubernetes error handler (#1102).  Uses `:aws-common`.
- `:target-aws-eks` (Phase 6): on `:target-kubernetes` and `:aws-common`; provisions and removes the
  EKS cluster.
- `:target-gcp`, `:target-azure` (Phases 7, 8): SDK, image, network, instances, native store (D11).
- Root: `DefaultCommandExecutor`, the neutral commands, K3s bring-up for VM targets, SSH, Kubernetes
  clients, proxy, server, REPL, kit and observability manifests, the composition root.
  `implementation` on `:target-api`; `runtimeOnly` on every target module (last Phase 5 PR).
- `compactor-lease` stays; `:target-aws` depends on it for `S3ConditionalObjects`.

**Same container configuration everywhere (M4).**  Kit and observability manifests have one source:
root's fabric8 builders and packaged resources.  A target module ships no manifest, template or image
reference.  It supplies typed values only: storage class, node access, service access, and the
**storage backend**.  The backend block in `mimir.yaml`, `loki.yaml`, `tempo.yaml`,
`pyroscope/config.yaml` and `tempo-backend.yaml` becomes one template value: the neutral resource
renders a `StorageBackend` (a kotlinx data class; S3, later GCS and Blob, with the credential source:
instance role or a namespace Secret) through `TemplateService`.  The plugin supplies the value, never
the text.  Components that exist only on some targets (AWS: `yace`, `sigv4-proxy`) are a declared
component set on the plugin.  Enforcement, each with a control, live from the first phase where the risk exists:
- a build check fails when a target module's jar holds a `k8s/`, `kits/`, `dashboards/` or
  observability config resource, or a class references root's manifest builder packages (control: add
  a `kits/x/kit.yaml` to `:target-api` in 3a, to `:target-aws` from 3b);
- `ManifestParityTest` (5a-ii, below) and `StorageBackendRenderTest` (5d; control: hard-code the S3 host).

**ManifestParityTest.**  "Render" means every fabric8 builder's output plus every kit's `*.template`
and `values.yaml.template` after substitution; Helm charts are compared by pinned chart name and
version from `kit.yaml`, never by rendered output.  For each registered plugin, it asserts equality on
the shared component set except the declared input fields (`StorageBackend`, storage class, node
selectors), and that the difference in components is exactly the plugin's declared set.  Control: make
one builder pick a different image when a plugin input has a given value.

**Leak sites.**  [`leaks.md`](leaks.md) gives every root-to-AWS import and every AWS-to-root import an
owner.  The Phase 5 ports, each with two adapters (AWS and Kubernetes) unless named otherwise:
- `ClusterLauncher`: `prepare(request): PreparedLaunch` (network, preflight, discovery with
  `FOUND_RUNNING`, replacement launches and capacity plan, the infrastructure record), then
  `launch(prepared, sink: LaunchSink)`.  `LaunchSink` gains `allLaunched()` (the barrier that
  releases the control pipeline) and `infrastructure(update)` (EMR and OpenSearch results).  It is
  bound only inside an optional `VmBringUp` (launcher plus the plugin's `BringUpPortSet` parts); `Up`
  runs the K3s bring-up when `VmBringUp` is bound and never checks a feature flag.  Its only adapter
  until GCP (Phase 7) is AWS: it is justified as a leak site, since root cannot name EC2 after
  `runtimeOnly`.
- `ClusterTeardown.teardown(request: TeardownRequest(dryRun, force, scope: TeardownScope)):
  TeardownOutcome`; `TeardownScope` is open, with a neutral `CurrentCluster`.  The AWS-only scopes
  (`--all`, `--packer`, `--vpc-id`) are an AWS `down` mixin that builds its own scope.
- `ClusterRecovery.recover(id: String): ClusterIdentity` for backup restore; AWS looks up by VPC id,
  Kubernetes by namespace label.
- Status: each plugin contributes `statusSections`; the server renders them.
- `AccountStore`, `ProfileSetupFlow`, `TargetPlugin`, `StorageBackend`.

**Enforcement.**  Each SDK is an `implementation` dependency of its module only.  After the last Phase 5
PR, root's `runtimeOnly` makes an import of a target-module class a compile error (#1058).  ArchUnit:
`PackageBoundaryTest` (stays in root with its SDK fixtures, the one named exception), the #745 rules,
`TargetBranchingTest`.  Each target module runs the SDK rule on its own classes.

## 4. Profile design

**Files.**  The new format is `profiles/<name>/profile.yaml` (P1).  `settings.yaml` is never written
or deleted by the new code.  kaml, `polymorphismStyle = Property`, `type` discriminator, written with
`writeTextAtomically`, mode 0600.

```yaml
email: <email>
destination:
  type: aws
  location: { region: us-west-2 }
  credentials: { type: aws-profile, name: my-sso-profile }   # or: access-key, accessKeyId, secretAccessKey
  keyName: easy-db-lab-...
  accountBucket: easy-db-lab-...
  sshTransport: direct
tailscale: { clientId: ..., clientSecret: ..., tag: tag:easy-db-lab }   # absent when never configured
axonOps: { org: ..., key: ... }                                       # absent when never configured
```

- Phase 1 ships `Profile`, the open `Destination` with `AwsDestination`, `AwsLocation`,
  `AwsCredentials`.  Later variants:
  - `KubernetesDestination(location: KubernetesLocation(context, namespacePrefix), kubeconfig:
    absolute path, store: StoreSettings)`, where `StoreSettings` is open (`S3StoreSettings(bucket,
    region, credentials)` now; GCS and Blob join it) (#1047);
  - `AwsEksDestination(location: AwsEksLocation(region), credentials, accountBucket)`;
  - `GcpDestination(location, credentials: ApplicationDefault | ServiceAccountKeyFile(path))` (#1052);
  - `AzureDestination(location, credentials: AzureCli | ServicePrincipal(...))`.
- `User` and the Jackson profile reader are deleted in Phase 1.

**`ProfileStore`** (a concrete class; its constructor takes the `SerializersModule` and a
`LegacyProfileReader`, both wired by root from Phase 1; the AWS side supplies the reader).
- `profile.yaml` exists: decode it.
- Otherwise `settings.yaml` exists and the reader says it holds credentials: migrate, write
  `profile.yaml`, return it.  No output, no event, one debug log line.
- `isSetup()`: `profile.yaml` exists, or the reader says `settings.yaml` holds credentials.
- `loadForSetup()` returns the flat key map setup prefills from, for either file: `profile.yaml` is
  flattened to the same keys, so a bad `sshTransport` in either file reaches setup as a value it can
  report and replace.
- **Saves** are a locked read-modify-write (the `ProxyEnvFile` pattern): take `profile.yaml.lock`,
  re-read, apply the change, write atomically.  Two processes saving `keyName` and `accountBucket`
  keep both.
- **Readers never hold a snapshot.**  Koin binds `ProfileAccess` (a function to `ProfileStore.load()`)
  and the AWS module binds `AwsDestinationAccess`; each read decodes the current file.  Every bucket
  and key reader in section 1 goes through it, so a bucket setup creates is seen by the AMI build in
  the same process.

**Setup UX** (`easy-db-lab profile setup`).
- New profile: lists the enabled destinations; with one it prints `Destination: AWS` and asks nothing.
- Existing profile: reviews that destination only; says how to make another profile.
- AWS: unchanged prompts; the AWS flow runs its image build directly (it owns `BuildImage` from 5c).
- Kubernetes (5a-ii): kubeconfig path (saved absolute), context, namespace prefix, store.
  Validation: API reachable, cluster-admin `SelfSubjectAccessReview`, the bucket reachable.
- EKS (Phase 6): region and AWS credentials only; the cluster is created by `up`.
- `init` on a Kubernetes target writes a single-context `<workspace>/kubeconfig` (0600).  On EKS, `up`
  writes it once the cluster exists; its exec stanza runs `easy-db-lab` from `PATH` with `env:
  EASY_DB_LAB_PROFILE=<target.profile>` and `EASY_DB_LAB_USER_DIR=<resolved user dir>`.
- The store's credentials reach pods on a Kubernetes target as a namespace Secret written at `up`.

**Gate for unfinished destinations** (5a-ii).  `EASY_DB_LAB_PREVIEW_DESTINATIONS`: comma-separated
types (`k8s`, `aws-eks`, `gcp`, `azure`) or `all`; AWS is always enabled; read from an injected map.
Setup offers an incomplete type only when named; `init` with one not named fails naming the variable;
commands after `init` ignore it; an unknown type fails listing the known ones.  Completeness is
`TargetPlugin.complete`, flipped per destination in Phase 9.

## 5. Phases

See [`phases.md`](phases.md).  **Phase 1 is the "profile setup first" deliverable**: the destination-shaped
profile, the migration, setup naming the destination and `profile show`.  The picker waits for 5a-ii
because a second flow needs `:target-kubernetes`, which needs the module split (Phase 3).

## 6-7. Issue map and earlier-branch reference

See [`issues.md`](issues.md).  Rejected by name: #1163's `EnvironmentRequirements.needsProfile`, its
`ClusterContractTest` "never asks the profile" test, and `ProfileRegion`.

## 8. Risks

- Phase 1 leaves `settings.yaml` alone, so earlier builds keep working; the Phase 1 real run proves it.
- 4a changes the shape only by dropping the four Jackson getter keys; encode and decode goldens guard it.
- `runtimeOnly` plus ServiceLoader fails only at run time; `DistributionSmokeTest` runs `profile show`
  from the unpacked `distTar`.
- The Rancher Desktop run uses amd64 images under emulation on an arm64 Mac.  Emulation may be slow
  enough to hit `up` deadlines, or may fail for some image.  A failure there is reported by image
  and handled in #1249 (native arm64), never by lengthening timeouts for every target.

## 9. Owner decisions (no open questions)

- EKS provisions in `up`; an existing EKS cluster uses `k8s`.  D16 stands.
- **Cassandra operator:** a later, separate feature, most likely written in Rust.  Out of scope; the
  plan only must not block it (a container database arrives as a kit; nothing in `:target-api` ties
  Cassandra to the VM image).
- **Real-run profiles:** the no-new-profiles rule is lifted for this work.  One named profile per
  non-AWS destination in the real `~/.easy-db-lab`, selected with `EASY_DB_LAB_PROFILE=<name>`:
  `rancher`, `k3s-ec2`, `eks`, `gcp`, `azure`.  AWS keeps `default`.  No per-test profiles.  A separate
  `EASY_DB_LAB_USER_DIR` isolates only the Phase 1 migration run.
- **CPU architecture:** native arm64 is follow-up issue #1249, outside this plan.  The Phase 5
  Rancher Desktop run uses the amd64 images under Rancher Desktop's emulation: a functional test
  only, never performance data.  Cassandra container images and arm64 Cassandra belong to the
  operator feature.
- **Run-1 kit:** `postgres` with `sysbench --target postgres`; emulation removes the arm64 constraint
  (the sysbench image is amd64 only).  `clickhouse` with `clickhouse-benchmark` is an optional second run.
