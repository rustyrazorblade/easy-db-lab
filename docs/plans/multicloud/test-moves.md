# Multi-cloud plan, Phase 3 annex: the 69 SDK-importing test files

Part of [`plan.md`](plan.md) (revision 3).  Found with `grep -rlE "^import software\.amazon\.awssdk" src/test
src/integrationTest` on `main` at `788fff517`: 49 unit, 20 integration.  Each file gets one of three
dispositions.  Paths are under `src/{test,integrationTest}/kotlin/com/rustyrazorblade/easydblab/`.

## Test fixtures

- `SharedLocalStack` moves to `:target-aws` `testFixtures`, with the SDK as
  `testFixturesImplementation` (never `testFixturesApi`).  It exposes neutral helpers only:
  `localStackObjectStore(): ObjectStore` (the S3 adapter over LocalStack), `createBucket(name)`,
  `listKeys(bucket, prefix)`, `bucketLifecycleRules(bucket): List<String>`, and the endpoint.  No SDK
  type appears in a helper signature.
- `TestModules` splits: the neutral half goes to `:target-api` `testFixtures` (3a), the AWS half to
  `:target-aws` `testFixtures` (3b).  `BaseKoinTest` goes with the neutral half.
- Root uses `testImplementation(testFixtures(project(":target-aws")))` and
  `integrationTestImplementation(...)` through 5g.  From 5h (root `runtimeOnly`), those root tests use
  only the helpers, so the dependency stays a fixtures dependency and needs no AWS class.
- **Build check (3b):** root test sources import `software.amazon.awssdk` only in
  `architecture/fixtures/Sdk*.kt`.  Root keeps the SDK on `testImplementation` for those fixtures
  only, because `PackageBoundaryTest` tests root's boundary and has no control without them.
  Control: add an SDK import to `UpTest`; the check fails.

## Moves to `:target-aws` in 3b (43 files)

- Unit, `providers/aws/`: `AWSCredentialsManagerTest`, `AwsErrorHandlerTest`,
  `PollUntilOrTimeoutTest` (its SDK cases; the neutral cases moved in 2a), `RetryUtilTest`,
  `ssm/SdkSsmSessionTerminatorTest`, `ssm/SsmSessionCommandTest`, `SsoSessionTokenFailureTest`.
- Unit, `services/aws/`: `AMIServiceTest`, `AMIValidationServiceTest`, `AwsInfrastructureServiceTest`,
  `AwsKeyPairServiceTest`, `AWSResourceSetupServiceTest`, `AwsS3BucketServiceTest`,
  `AwsWaitsTransientErrorTest`, `DataBucketTeardownTest`, `Ec2AccountCapacityTest`,
  `EC2InstanceReplacementTest`, `EC2InstanceServiceScaleTest`, `EC2InstanceServiceTest`,
  `EC2InstanceStateReaderTest`, `EC2SecurityGroupServiceTest`, `EC2VpcServiceTest`,
  `EMRProvisioningServiceTest`, `OpenSearchServiceTest`, `ProfileResourceMarkersTest`,
  `S3ObjectStoreTest`, `SparkJobStateMappingTest`, `SshIngressServiceTest`.
- Unit, elsewhere but testing AWS classes: `di/AwsModulesResolutionTest`, `di/AWSModuleTest`,
  `providers/AwsAdaptersTest`, `providers/RetryUtilTest`, `providers/ssh/SshRouteBindingTest` (the
  binding is in the AWS Koin module after 2l), `services/EMRSparkServiceTest`,
  `services/EMRSparkServiceJobWaitTest`.
- Integration, `services/aws/`: `AMIServiceIntegrationTest`, `AwsBuildSitesIntegrationTest`,
  `AwsInfrastructureServiceIntegrationTest`, `AwsS3BucketServiceMarkerTagsIntegrationTest`,
  `Ec2AccountCapacityIntegrationTest`, `EC2SecurityGroupServiceIntegrationTest`,
  `EC2VpcServiceIntegrationTest`, `S3ObjectStoreIntegrationTest`.
- Detekt: `baseline-test.xml` entries for `EC2InstanceServiceTest`, `EMRProvisioningServiceTest` and
  `EC2SecurityGroupServiceTest` are fixed in code in 3b.  The convention plugin has no baseline.

## Stays in root, rewritten through neutral helpers or ports in 3b (24 files, counting the two fixture files above)

- Integration, observability and storage (bucket reads through `localStackObjectStore()` and
  `listKeys`/`bucketLifecycleRules`): `commands/DownS3NoExpiryIntegrationTest`,
  `configuration/compactor/CompactorPodIntegrationTest`, `configuration/mimir/MimirIntegrationTest`,
  `configuration/pyroscope/PyroscopeIndexDurabilityIntegrationTest`,
  `configuration/tempo/TempoBlockDurabilityIntegrationTest`,
  `services/ClusterBackupServiceS3IntegrationTest`, `services/documents/DocumentServiceIntegrationTest`,
  `services/TeardownFlushIntegrationTest`, `services/TenantDirectoryIntegrationTest`,
  `services/aws/CompactorLeaseReaderIntegrationTest` (the reader is root code after 2l; the test moves
  to `services/` and uses the fixture's `ConditionalObjects`).
- Unit, failure classification: `services/CommandFailureReporterTest`,
  `commands/ShowIamPoliciesCredentialFailureTest`, `proxy/ProxyModuleConnectHintTest` and
  `commands/DownDataBucketFailureTest` throw a project-owned exception through a fixture
  `ProviderErrorHandler`; their SDK-specific cases move into `AwsErrorHandlerTest`.
- Unit, commands and wiring that name AWS types: `commands/UpTest`, `commands/UpVpcCidrTest`,
  `commands/spark/SparkStatusTest`, `commands/profile/SetupProfileTest`,
  `services/GrafanaDeployServiceTest`, `di/KoinModulesResolutionTest`, `BaseKoinTestExample`: in 3b
  they use the AWS fixture module and its builders (no SDK import).  In 5c-5d they follow their code:
  `SparkStatusTest`, `SetupProfileTest` and `UpVpcCidrTest` move to `:target-aws` with `spark/*`, the
  setup flow and the AWS `prepare`; `UpTest` keeps only the neutral `Up` cases against a fixture
  `VmBringUp`; `GrafanaDeployServiceTest` uses a fixture `AccountStore`.
- Integration, setup: `commands/profile/SetupProfileIntegrationTest` stays in root through 5b and
  moves to `:target-aws` with the setup flow in 5c.
- `TestModules` (split, above); `integrationTest/SharedLocalStack` (moved, above).

## Stays in root unchanged (2 files)

- `architecture/fixtures/SdkOnlyInCatch.kt`, `architecture/fixtures/SdkTypeInField.kt`: the
  `PackageBoundaryTest` controls.  The only SDK imports allowed in root tests.

## Root tests after 5h

`UpTest`, `DownTest` (new neutral cases) and `StatusTest` run against fixture plugins from
`:target-api` `testFixtures` (a fake `VmBringUp`, `ClusterTeardown` and `statusSections`).  Root
never has `testImplementation(project(":target-aws"))`; only its `testFixtures`, for the LocalStack
helpers.
