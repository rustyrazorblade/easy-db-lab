# Multi-cloud plan, section 5: phases

Part of [`plan.md`](plan.md) (revision 3).  Each item is one PR unless it says otherwise.  Tiers: **unit**
(`src/test`, CI), **integration** (`src/integrationTest`, TestContainers, CI), **real** (a real
cluster run before the PR is marked ready; AWS runs use the default profile and
the off-hours shutdown opt-out tag).  Every test names a control: break the check, see it fail, revert.

**Every phase is done when:** its tests exist and pass in `./gradlew check` (all modules), its real
run's commands and output are in the PR, its specs and docs are updated, `openspec validate --all`
passes, and the five review lenses have no blocking findings.  **Evidence rule:** the PR body lists
each control with the failing test name and the assertion line it produced.

## Phase 1: profile destinations (N1; OpenSpec `profile-destinations`) - the "setup first" deliverable

- Scope: `profile.yaml`; `ProfileStore` (injected `SerializersModule` and `LegacyProfileReader`,
  locked saves, flattened `loadForSetup`); `ProfileAccess`/`AwsDestinationAccess` read at each use by
  every bucket and key reader; setup names the destination; `profile show`; `User` removed; stale
  `settings.yaml` text fixed.  The destination picker waits for 5a-ii ([`plan.md`](plan.md) section 5).
- Specs: `setup`, `profile-command-group`.  Docs: `docs/getting-started/setup.md`,
  `docs/reference/commands.md`, `configuration/CLAUDE.md`, `commands/CLAUDE.md`.
- Tests: the change's design "Test plan".  Real: on a copy of `~/.easy-db-lab` (via
  `EASY_DB_LAB_USER_DIR`), `profile show`, the `profile setup` review path, a 3-node
  `init`/`up`/`down`; then main's build runs `profile show` on the same copy and matches.
- Done also when: `settings.yaml` is byte-identical before and after the run (`cmp`).

## Phase 2: prerequisites (pure moves and inversions; no spec change)

- 2a #1059 (retry split): the generic factories, `pollUntil`, `pollUntilOrTimeout` to a neutral package.
- 2b-c #1049 (Constants move), two PRs as the issue states.
- 2d-k #745 (package cycles), one PR per cycle item, each with its ArchUnit cycle rule.
- 2l Inversions ([`leaks.md`](leaks.md) A and B): `SshNotReadyException`; the AWS Koin module binds one
  `SshRoute`; `LokiQueryService`, `LogQl`, `pyroscopeIngestBaseUrl` neutral; `Ec2K3sBringUp`
  composition to root; `CompactorLeaseReader` to root; `InitConfig.fromInit` into `Init`;
  `TailSignal` beside `ClusterState`; `mergeByAlias` beside `ClusterStateWriter`; `toEvent` to
  `kernel/`.  Gate: `KoinModulesResolutionTest`.  Real: 3-node AWS run with `sshTransport: ssm`.
- 2m (the round-2 `ImageBuildSupport` port) is dropped; the image pipeline moves whole in 5c.
- 2n `ObjectStore` narrowed to `put`, `get`, `list`, `delete`, `head`; `ObjectStoreFiles` builds the
  directory and content helpers.  `ObjectStoreFilesTest` against `InMemoryObjectStore`.
- 2o #1061 (neutral storage path) and 2p #1055 (neutral kit store variables).
- 2q `core` folds into `configuration` as kotlinx; `Context` drops `YamlDelegate`.  First a golden
  test: `UpdateConfig` patches a real `cassandra_latest.yaml` sample and every key, value type and
  null survives (control: write through `toString()`).  `UpdateConfig`, `WriteConfig` and `Hosts`
  keep a Jackson YAML mapper in root, outside `Context`, until a later kaml move passes that golden.
- 2r `InitConfig` split into neutral `InitConfig` plus open `TargetInitConfig` (`AwsInitConfig`),
  JSON paths unchanged (hand-written serializer); `InitConfigShapeTest` round-trips a main fixture.
- Real: 3-node AWS runs after 2a, 2l and 2n (live paths).

## Phase 3: module split (N2, #1058)

- 3a `:target-api` extracted with [`plan.md`](plan.md) section 3's contents and [`leaks.md`](leaks.md) B's "to
  `:target-api`" list.  Build: a `build-logic/` convention plugin absorbs the root `subprojects {}`
  block (JVM target, warnings as errors, detekt JDK gate) and gives every module, `compactor-lease`
  included, the unit and integration tiers, ktlint, detekt (no baseline) and Kover with a per-module
  floor; root aggregates Kover; `org.gradle.parallel=true`; a shared `BuildService` with
  `maxParallelUsages = 1` serializes every Docker-using test task; `sourceTreesReadByTests` lists every
  module.  The provider-name check (control: add `AwsThing`).  The M4 one-manifest-source check, applied to every module except root: it fails when a module's jar holds a `k8s/`, `kits/`, `dashboards/` or observability config resource, or a class references root's manifest builder packages (control: add `kits/x/kit.yaml` to `:target-api`).  Fixtures per [`test-moves.md`](test-moves.md).
- 3b `:target-aws` extracted: `providers/aws`, `services/aws`, `services/bringup/aws`, the AWS Koin
  modules, [`leaks.md`](leaks.md) B's "to `:target-aws` in 3b" list, the IAM and SSM resources; tests per
  [`test-moves.md`](test-moves.md).  Root keeps `implementation(:target-aws)` and loses the SDK except the
  `PackageBoundaryTest` fixtures.  Done also when: `:target-aws` compiles with only `:target-api` and
  `compactor-lease`.
- Specs: none.  Docs: root `CLAUDE.md` modules, `providers/CLAUDE.md`, `services/aws/CLAUDE.md`,
  `docs/development/overview.md`, `bin/CLAUDE.md`, WORKFLOW.md local gates.
- Tests: a check task asserts `check` runs every module's `integrationTest`.  `DistributionSmokeTest`
  (integration, from 3b) unpacks `distTar` outside the checkout, asserts each target module jar in
  `lib/` and the start script's `CLASSPATH` naming it, and runs `profile show` with
  `EASY_DB_LAB_USER_DIR` set to a fixture directory (control: delete the `:target-aws` jar from `lib/`).
  The Jib image uses the same `lib/` layout; one Jib run asserts the same jars.  Real: AWS 3-node run.

## Phase 4: Target in state.json (N3)

- 4a `state.json` moves to kotlinx.  The shape changes only by dropping Jackson's getter keys
  `allInstanceIds`, `controlHost`, `isInfrastructureUp`, `isRunningCassandra`.  `ClusterStateGoldenTest`
  decodes main's Jackson fixtures (Instants, `ServerType` keys, EMR, OpenSearch, legacy keys, the four
  getter keys ignored) and an encode golden equals the fixture minus those keys (control: drop a
  field's serializer).
- 4b `Target(profile, location, infrastructure)` recorded by `init`; `Location` open; region only in
  `target.location`; `AwsInfrastructure` and `AwsInitConfig` under `target`; `TemplateService` drops
  the profile fallback; the legacy read in root; the workspace/profile check; target-less commands
  skip the `target` field.
- `jq` readers of `state.json`, each updated if its key moves and each with a `testScripts` case on a
  kotlinx-written 4b fixture: `bin/setup-spark-cluster:136,163-182` (`.hosts.Cassandra`, `.s3Bucket`,
  `.initConfig.region`), `bin/test-spark-bulk-writer-s3-iam:83` (`.dataBucket`),
  `bin/export-workload-metrics:59` (`.initConfig.tenant`, kept), `.claude/skills/agent-test/SKILL.md:283,342`
  (`.s3Bucket`, `.dataBucket`), `docs/user-guide/spark.md:441` (`.dataBucket`).  Top-level keys that
  keep their path: `hosts`, `s3Bucket`, `dataBucket`, `initConfig.tenant`.
- Specs: `cluster-lifecycle`.  Docs: `configuration/CLAUDE.md`, `docs/user-guide/spark.md`.
- Tests (unit): `TargetSerializationTest` (unknown type fails naming it); `LegacyTargetReadTest`
  (region from `initConfig`; from `infrastructure` only when `initConfig` is null; else fails naming
  the file; never the profile; no write; the next save records the active profile);
  `WorkspaceProfileCheckTest`; `CleanUnknownTargetTest` (`clean` runs with an unknown type).
  Bring-up unchanged: `ClusterStateWriterTest`, `NodeBringUpTest`, `UpTest` stay green.  Real: AWS
  3-node run, plus `down` of a cluster brought up by the release before 4b.

## Phase 5: existing Kubernetes cluster (#1047 rewritten; absorbs #1082, #1102)

Each PR names its real run.  Rancher Desktop runs use the `rancher` profile, the bare K3s runs the
`k3s-ec2` profile (`EASY_DB_LAB_PROFILE=<name>`, one profile each, in `~/.easy-db-lab`); AWS runs `default`.
- 5a-i `:aws-common` extracted (credentials, client factory, STS, error handler, S3 store); pure move.
  Real: AWS 3-node regression.
- 5a-ii `TargetPlugin`, ServiceLoader, per-plugin `SerializersModule`, `Event.Provider`, the gate,
  `ProfileSetupFlow` and the picker, `setupModule()`; `:target-kubernetes` with its setup flow; `init`
  refused for it ("not available yet").  `ManifestParityTest` lands here, when the second plugin registers (control: one builder picks a different image for one plugin input).  Real: AWS regression plus Rancher Desktop `profile setup`.
- 5b Kubeconfig-only clients (#1089), `LocalClusterTooling`, CI installs `kubectl` and `helm`, the
  Homebrew tap `depends_on "kubectl"`/`"helm"` edit.  Real: AWS regression.
- 5c Command base, annotations, neutral mixins to `:target-api`; `TargetPlugin.commands` and
  `initMixins`; the AWS-only commands, the image pipeline, the AWS setup flow and the Spark/OpenSearch
  mixins to `:target-aws`; AWS events to `Event.Provider`; `@RequiresTargetFeature(NODE_SSH,
  VM_IMAGE_DB)`.  Real: AWS regression including `profile setup` with an AMI build.
- 5d `VmBringUp`/`ClusterLauncher`, `ClusterTeardown` with the AWS `down` mixin, `ClusterRecovery`,
  `statusSections`, `AccountStore`, `StorageBackend` with `StorageBackendRenderTest` (control: hard-code the S3 host); namespace-per-cluster `init`/`up`/`down` on a
  Kubernetes target.  Real: Rancher Desktop `init`/`up`/`down` with these gaps named (no
  port-forward Grafana, backends not yet Services), plus AWS regression.
- 5e Port-forward access (#1090), backends as Services (#1091), collector split (#1092).  Real: AWS
  regression plus Rancher Desktop with Grafana through port-forward.
- 5f Capability probe (#1096) in `KubernetesInfrastructure`.  Native arm64 images and downloads
  (and any architecture check) are follow-up issue #1249, outside this plan.
- 5g Audit: every M4 check (3a resource and class-reference check, 5a-ii `ManifestParityTest`, 5d `StorageBackendRenderTest`) covers every module and plugin that exists; each control re-run.
- 5h root `runtimeOnly` on target modules; `ServicesModule`/`KoinModules` AWS bindings to the AWS
  module; the legacy `state.json` read deleted.  Gate: [`leaks.md`](leaks.md) grep A finds nothing.  Real:
  AWS regression and the full Rancher Desktop run.
- Specs: `setup`, `cluster-lifecycle`, `networking`, `cluster-tooling`.  Docs: new
  `docs/user-guide/kubernetes-target.md` (Rancher Desktop), `docs/reference/commands.md`.
- Tests (unit): `PreviewGateTest` (five cases, env injected, fixture plugin); `TargetResolutionTest`
  (two fixture plugins, REPL `init` swaps bindings); `SetupPluginLoadTest` (new profile loads the
  picked plugin's setup module only); `TargetBranchingTest` (control: a `when` on a `Location`
  subtype); `PluginCommandVisibilityTest` (AWS commands absent on a Kubernetes target);
  `NamespacePerClusterTest` (two workspaces, one profile, two namespaces).
- `TargetContractTest` (unit, abstract, in `:target-api` fixtures, run per module): setup validation,
  `init` records the target, mismatch failure, serializer round trip, `Location` equality (equal
  copies match, a changed field does not).
- `TargetLifecycleContractTest` (integration, per module, stateful backing; no mocks): `launch` or
  namespace creation, the backing's own API sees what was created, `teardown` removes it and only
  it, and the store round trip.  AWS: LocalStack.
  Kubernetes: a dedicated K3s container per test (node labels are cluster-scoped) on a shared Docker
  network with LocalStack, preloaded with the observability images through `K3sPreloadedImages`
  (`Constants.Testing.K8S_UP_PRELOAD_IMAGES`, timeout `K8S_UP_DOWN_TIMEOUT`); asserts that its
  namespace and labels are removed and another namespace survives.
- Real, final: (1) Rancher Desktop (`rancher` profile), context pinned to `rancher-desktop`: setup,
  `init`, `up`, the `postgres` kit with `sysbench --target postgres`, Grafana through port-forward,
  `down`; optionally a second run with `clickhouse` and `clickhouse-benchmark`; (2) bare K3s on EC2 from
  `bin/dev-bare-k3s-host` (dev-only, not packaged: creates the host tagged to opt out of the off-hours shutdown with a
  security group open to the caller's IP only, prints the kubeconfig, and removes both on `--down`;
  `testScripts` case on its argument handling); (3) the AWS 3-node regression.
- Done also when: the Rancher Desktop run passed with the amd64 images under Rancher Desktop's
  emulation on the arm64 Mac.  It is a functional test only; its numbers are never performance data.
- Done also when: `k8s` is still gated (`complete = false`) unless the owner ungates it (Phase 9).

## Phase 6: AWS EKS (N4) - provisions the cluster

- `:target-aws-eks` on `:target-kubernetes` and `:aws-common`.  `up` creates the EKS control plane
  and a managed node group, records them in `AwsEksInfrastructure`, writes the workspace kubeconfig;
  `down` deletes the namespace's workloads, the node group and the cluster.  IAM policy rendering and
  the account bucket move to `:aws-common`; in-process EKS token; S3 through Pod Identity; ECR pulls.
  An existing EKS cluster uses the `k8s` destination; no EKS path for it.
- Specs: `setup`, `cluster-lifecycle`.  Docs: `docs/user-guide/eks-target.md`.
- Tests (unit): `EksTokenTest` against a known presigned-URL vector (control: change the signing
  region); `TargetContractTest`; `EksTeardownOrderTest` (node group before cluster).  Integration: a
  real `kubectl` calls the installed `easy-db-lab` as its exec plugin with both env lines (control:
  drop `EASY_DB_LAB_USER_DIR`).  Lifecycle: covered by the real run (no EKS emulator).  Real: a 3-node
  EKS run, `down` leaves no cluster or node group.

## Phase 7: GCP (#702 and children #1052, #1051, #1053, #1054, #1050, #955; needs #961)

- `:target-gcp` with `GcpDestination`, image build (a shared seam with AWS only if both share code),
  network, instances, `VmBringUp`, GCS `ObjectStore` and `StorageBackend`, error handler.
- Tests: `TargetContractTest`; `TargetLifecycleContractTest` store part against fake-gcs-server;
  compute lifecycle only by the real run; `ManifestParityTest` includes GCP.  Real: GCP 3-node run.

## Phase 8: Azure (#40)

- As Phase 7, with Blob through Azurite.  Real: Azure 3-node run.

## Phase 9: ungate

- One PR per destination sets `complete = true`.  Bar: its contract suites pass; two consecutive real
  3-node runs (kit, observability, `down`) pass; its user guide page exists; the owner says so.
