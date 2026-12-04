# Multi-cloud plan, section 3 annex: leak sites in both directions

Part of [`plan.md`](plan.md) (revision 3).  Found on `main` at `788fff517`.  The test-file inventory is
[`test-moves.md`](test-moves.md).

## A. Root code that imports AWS adapters

Found with `grep -rnE "^import com.rustyrazorblade.easydblab.(providers.aws|services.aws|services.bringup.aws)"`
over root files outside those packages.  Root keeps `implementation(:target-aws)` until the last
Phase 5 PR (5h), which runs only when this grep finds nothing.
- Retry and polling (`RetryUtil`, `pollUntil`, `pollUntilOrTimeout`) in `AnnotationMirror`,
  `BackendWorkloads`, `DefaultK8sNamespaceOperations`, `KitWorkloadProbe`, `StressJobService`,
  `TempoTailFlush`, `TelemetrySenders`, `metrics/*`, `docker/ContainerExecutor`,
  `proxy/ProcessSocksProxyService`, `commands/UpOperatorRoute`: neutral package, #1059, 2a.
- `providers/ssh/SshNotReady.kt`, `commands/exec/ExecRun` (`SsmForwardNotReadyException`): neutral
  `SshNotReadyException` the SSM exception extends, 2l.
- `providers/ssh/SSHModule.kt` (`SsmSshRoute`, `RegionalSsmRoutes`): the AWS Koin module binds the one
  `SshRoute` it chose from its destination's transport; `SSHModule` takes that `SshRoute` and never
  sees `SshTransport`, 2l.
- `services/aws/EMRSparkService` (`LokiQueryService`, `LogQl`) and `EMRProvisioningService`
  (`pyroscopeIngestBaseUrl`): the interfaces and function go neutral, 2l.
- `services/bringup/aws/Ec2K3sBringUp` (`K3sBringUpSteps`): composition moves to root, 2l.
- `commands/observability/CompactorStatus` (`CompactorLeaseReader`): reader to root `services/`
  over `ConditionalObjects`; the AWS module binds the S3 adapter, 2l.
- `services/aws/AwsS3BucketService`, `AwsKeyPairService` (`UserConfigProvider`): `ProfileStore`, Phase 1.
- Image pipeline: `containers/Packer*`, `BuilderCleaner`, `BuildSite(s)`, `services/aws/AwsBuildSites`,
  `commands/BuildImage`, `BuildBaseImage`, `BuildCassandraImage` (`AWSCredentialsManager`,
  `AWSResourceSetupService`, `ProfileResourceMarkers`), `packer/`: move whole to `:target-aws`, 5c.
  No port: the pipeline is AWS-only (`amazon-ebs`, SSM session manager, AWS credentials, `Event.Ami`).
  A shared image-build seam is extracted in Phase 7 only if GCP really shares code.
  `BuildArgsMixin --region`/`-r` is removed in 5c: an image builds in the profile's region, because no
  flag picks a destination.
- `services/CassandraBuildCatalog`, `cassandraversions/VersionSources`, `GrafanaDeployService`
  (`AwsS3BucketService`, `BucketRegion`): `AccountStore`, 5d.
- `commands/Up` (19 AWS types), `ClusterProvisioningService`: `ClusterLauncher` inside `VmBringUp`
  ([`plan.md`](plan.md) section 3), 5d.  The VPC CIDR retry (`Up.kt:366`) moves into the AWS `prepare`.
- `commands/Init` (instance-type checks, `SparkInitMixin`, `OpenSearchInitMixin`): the checks go into
  the AWS `ClusterLauncher.validate`; the mixins move to `:target-aws` and come back through
  `TargetPlugin.initMixins`, 5c.
- `commands/Down`, `TeardownPlanner`, `LiveInfrastructureLookup`: `ClusterTeardown` plus the AWS
  `down` mixin for `--all`, `--packer` and `--vpc-id`, 5d.
- `server/StatusCache`, `server/ClusterStatusCollector`: `statusSections` per plugin (AWS: VPC,
  security-group rules, EMR, OpenSearch), 5d.
- `BackupRestoreService` (`VpcService`): `ClusterRecovery.recover(id)`, 5d.
- `commands/profile/SetupProfile`: the AWS `ProfileSetupFlow` in `:target-aws`, which calls the image
  build directly (no `CommandExecutor` hop), 5c.
- AWS-only commands (`spark/*`, `opensearch/*`, `ingress/*`, `aws/Vpcs`, `PruneAMIs`, `ConfigureAWS`,
  `ShowIamPolicies`, the image builds): `TargetPlugin.commands`, 5c.
- `services/ServicesModule`, `di/KoinModules` (AWS bindings): the AWS Koin module, 5h.

## B. AWS code that imports root types (reverse leaks)

Found with `grep -rhE "^import com.rustyrazorblade.easydblab\." providers/aws services/aws
services/bringup/aws`, minus those packages.  `:target-aws` cannot depend on root, so every type gets
an owner.  **3a done criterion:** after 3b, `:target-aws` compiles with only `:target-api` and
`compactor-lease` on its classpath.
- To `:target-api` in 3a, as is: `Constants` (neutral objects), `events.Event`/`EventBus`,
  `kernel.*` (`ProviderErrorHandler`, `ProviderErrorKind`, `ErrorDescription`, `CommandFailedException`,
  `ProviderResponse`), `ServerType`, `ClusterHost`, `Host`, `NodeGroup`/`nodeGroups`, `Arch`,
  `ClusterState`/`ClusterStateManager`/`update`, `ClusterS3Path`, `Context`, `TemplateService`,
  `services.ObjectStore`, `messageOrString`, `shellQuote`, `runCleaningUpOnFailure`,
  `runCatchingInterruptibly`, `runCatchingException`, `PackagedExecutable`, `DockerException` (with
  `Docker` and `docker/ContainerExecutor`), `network.CidrBlock`/`Ipv4Cidr`/`InvalidCidrException`,
  `services.ExternalIpService`, `exceptions.ConfigurationException`, `providers.ssh.SshRoute`/
  `SshEndpoint`/`OpenSshPublicKey`/`isSshNotReady`, `profiling.pyroscopeIngestBaseUrl`,
  `services.LokiQueryService`/`LogQl`, `services.SparkService`/`SparkJobState`/`SparkJobRequest`,
  the bring-up ports `InstanceTracker`, `Ticker`, `OperatorRoute`, `InstanceWatch`, `InstanceFleet`,
  `InstanceAddresses`, `ClusterStateWriter`, `BringUpPortSet`, and `configuration.CniMode`.
- Inverted before 3a:
  - `ClusterState` imports `commands.Init`: `InitConfig.fromInit` moves into `Init`, 2l.
  - `ClusterState` imports `services.TailSignal`: `TailSignal` moves with `ClusterState` (it is a
    state value), 2l.
  - `ClusterStateWriter` imports `services.mergeByAlias` from `ClusterProvisioningService`: the
    function moves next to `ClusterStateWriter`, 2l.
  - `services.toEvent` lives in `CommandFailureReporter.kt:74`: it moves to `kernel/`, 2l.
  - `TemplateService` reads `user.region`: the fallback is removed in 4b (region comes from
    `target.location`); until then it reads `ProfileAccess`, Phase 1.
- To `:target-aws` in 3b: `configuration.Policy`, `AwsKeyName`, `EMRClusterState`, `EMRClusterInfo`,
  `emr.OtelBootstrapResource` (with `configuration/emr/` resources), `exceptions.AwsTimeoutException`,
  `SshTransport`, the AWS `Constants` objects (`AWS`, `EMR`, `S3`, `Ssm`, `OpenSearch`, `Packer`, the
  SDK package names at `Constants.kt:554-560`), and `AwsInitConfig` (split out of `InitConfig` in
  2r, below).
- Through `:target-api` (3a), then to `:target-aws` with the image pipeline (5c):
  `containers.BuildSite(s)`, `BuilderInstance(s)`.  They carry no provider name; 5c removes them from
  the neutral module once root no longer runs the image build.
- To `:target-aws` in 5c: `commands/mixins/SparkInitMixin`, `OpenSearchInitMixin` (with the command
  base and `TargetPlugin.initMixins`).
- `configuration.User`, `UserConfigProvider`: deleted in Phase 1 (`ProfileStore`, `AwsDestinationAccess`).
- `compactorlease.LeaseRecord`, `compactorlease.aws.S3ConditionalObjects`: `compactor-lease`, as today.

**Ordering note on `InitConfig`.**  Phase 3 precedes Phase 4, so the split of `InitConfig` into the
neutral `InitConfig` plus the open `TargetInitConfig` (`AwsInitConfig`: EBS, AMI, Spark, OpenSearch)
is 2r, after 2l moved `fromInit` into `Init`.  2r keeps today's JSON paths (the AWS fields stay under
`initConfig` through a hand-written serializer); 4b moves them under `target` with the other shape
changes.  So `InitConfig` reaches `:target-api` in 3a with no AWS field, and the 3a provider-name
check holds.

## C. Root modules after 5h

`di/KoinModules` lists only neutral modules plus `plugins.map { it.module(target) }`.  The 5h gate is
grep A returning nothing and `KoinModulesResolutionTest` resolving every binding with the AWS plugin
on the runtime classpath only.
