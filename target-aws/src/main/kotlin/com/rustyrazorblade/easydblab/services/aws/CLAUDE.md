# AWS Services Package

This package contains AWS service classes that implement business logic on top of the low-level SDK wrappers in `providers/aws/`.

The neutral ports these classes implement (`ObjectStore`, `SparkService`, `SparkJobState`, `BuildSites`, `ClusterStoragePath`) live in the `target-api` module under the same packages; the AWS adapters stay here. `S3ObjectStore` and `S3Uri` are in this package too, but in the shared `aws-common` module (`aws-common/src/main/kotlin/.../services/aws/`).

## Directory Structure

```
services/aws/
├── CLAUDE.md                  # This file
├── AwsS3BucketService.kt     # the VM target's `S3BucketAdmin`, delegating to aws-common's `S3BucketAdminClient`; the account bucket through AccountBucketCreator, then the bucket policy naming the VM and EMR roles
├── AccountBucketCreator.kt   # aws-common: the account bucket (`easy-db-lab-<uuid>`) and its profile, owner and marker tags, over `S3BucketAdmin`; no policy (the VM caller adds it)
├── AWSResourceSetupService.kt # IAM resource setup (roles, instance profiles)
├── AwsInfrastructureService.kt # VPC infrastructure creation and teardown orchestration (the network part through VpcNetworks)
├── ClusterVpc.kt              # aws-common: a cluster's VPC, subnets, gateway and security group for `up` (find or create, auto-CIDR, tags, ingress rules); `authorizeIngressReported`
├── VpcNetworks.kt             # aws-common: discover and tear down one VPC's network (ENI wait, security groups, route tables, subnets, gateway, VPC); `guardedTeardownStep`, `teardownError`
├── EC2VpcService.kt           # aws-common: VPC resource management (implements VpcService; delegates SecurityGroupOperations to EC2SecurityGroupService)
├── EC2SecurityGroupService.kt # aws-common: security groups: find/create, authorize, exact revoke, revoke-all, describe, delete (implements SecurityGroupOperations)
├── Ec2TagSpecification.kt     # aws-common: the tag specification both EC2 services put on what they create
├── SshIngressService.kt       # SSH ingress for ingress allow / revoke: IngressResult, AllowOutcome, RevokeOutcome
├── InstanceTypeReader.kt     # aws-common: InstanceTypeCapabilities (instance store, architectures) from DescribeInstanceTypes
├── AwsCredentialSetup.kt     # aws-common: profile setup's credential prompts, the STS check with its retries, and the policy display
├── EC2InstanceService.kt      # Instance lifecycle: launches the missing ordinals (`InstanceCreationConfig.indexes`), per-subnet batched RunInstances (runs of ordinals `subnets` apart, chunks of 100, client token, throttle retry, ordinal launch tags), reports each batch before naming it, Name tags, waits in batches of 100 (the running wait fails at once on an instance EC2 reports shutting-down, terminated, stopping or stopped, naming its ID, alias and state, each instance once; a re-run of `up` launches a replacement under the same name), paginated discovery that names an untagged instance from its ordinal tags
├── InstanceSpecFactory.kt     # Instance specs; `missingOrdinals` is the one source of the ordinals to launch, for the launch and the capacity plan
├── RunInstancesRequests.kt    # The launch plan (`LaunchBatch` per RunInstances call) and the request, shared by the launch and its dry run (which asks about the first batch); `OrdinalRun` (first ordinal, stride, count) and its launch tags
├── AccountCapacity.kt         # The account facts the pre-launch checks read (port), LaunchDryRun, InstanceFamily
├── Ec2AccountCapacity.kt      # AccountCapacity from EC2 and Service Quotas; the dry run is on the EC2 throttle retry
├── LaunchCapacityPreflight.kt # The pre-launch capacity checks and the launch dry run, for the new instances only
├── AMIService.kt              # AMI lifecycle: CRUD, pruning, validation (implements AMIValidator); `deleteWithSnapshots` returns an AWS failure as `AmiDeletion.Failed`
├── AMIValidationService.kt    # AMI validation types and exceptions
├── AMIResolver.kt             # AMI resolution interface and implementations
├── AwsInitSettings.kt         # The only way neutral code reads the AWS init fields: emrRequested, openSearchRequested, resolveAmiId, emrClusterConfig, openSearchDomainConfig, withEmr
├── EMRService.kt              # EMR cluster management (find, terminate, wait)
├── EMRSparkService.kt         # Spark job execution (implements SparkService)
├── EMRProvisioningService.kt  # Creates the EMR cluster for `up` and `spark init`; reads the bootstrap stderr from S3 when it fails
├── DataBucketTeardown.kt      # The data-bucket side of `down`: stops request metrics, deletes only empty data buckets (MetricsStop, DataBucketSweep)
├── OpenSearchService.kt       # OpenSearch domain management
├── S3ObjectStore.kt           # aws-common: the five ObjectStore primitives over S3, with AWS retry; no events; renders and reads s3:// URIs
├── S3Uri.kt                   # aws-common: the only place the s3:// scheme is written or parsed; PackageBoundaryTest fails a class outside the adapters that uses it
├── S3KitStore.kt              # The kit storage contract (STORE_* variables) rendered as S3 URLs, endpoint and node identity
├── EmrLogPaths.kt             # Where EMR writes its logs under the cluster prefix: the root and one step's log file
├── S3CompactorLeaseSource.kt  # The neutral `services/CompactorLeaseSource` port on S3: the bucket's region, and the compactor lease document read from S3 in it, for `services/CompactorLeaseReader`
├── AwsBuildSites.kt          # The AWS adapter of containers/BuildSites: an AMI build's packer network, key pair (imported into a non-profile region, deleted on close) and builders, in its own region
├── AwsKeyPairService.kt       # Creates the EC2 key pair for profile setup (both marker tags); saves secret.pem owner-only; backfills a missing marker on an existing key pair (up, build-image, profile setup)
├── ProfileResourceMarkers.kt  # The image builds' backfill: ensures the account bucket and gives it and the key pair any missing marker tag
├── AwsServicesModule.kt       # Koin bindings for this package
├── BucketRegion.kt            # A bucket's region from GetBucketLocation; the compactor and the Grafana documents proxy sign for it, and `AccountBucketSetup` records it in the cluster state for `S3KitStore`
└── DataDiskRequirement.kt     # Every node needs a data disk: db has instance store or --ebs.type, control and app have instance store (checked by init, and by InstanceSpecFactory for db)
```

## What Belongs Here vs `providers/aws/`

**Here (services/aws/):** Business-logic services that:
- Are injected into commands via Koin
- Orchestrate multiple AWS operations
- Implement service interfaces (`VpcService`, `ObjectStore`, `SparkService`, `AMIValidator`)
- Contain domain-specific logic beyond simple SDK calls

**In providers/aws/:** Low-level infrastructure:
- `AwsIamRoles.kt`, `AccountIdentity.kt`, `EC2.kt` — direct SDK wrappers
- Data types, type aliases, enums
- `RetryUtil` — the AWS retry policies (the neutral ones are in `kernel/retry`)
- Interfaces (`VpcService`, `AWSClientFactory`)
- Policy definitions
- Credentials management

## Service Pattern

All AWS services follow this constructor pattern:

```kotlin
class ServiceName(
    private val awsSdkClient: AwsSdkClient,  // AWS SDK client (from Koin)
) {
    companion object {
        private val log = KotlinLogging.logger {}
    }
}
```

Key conventions:
- Internal logging via `KotlinLogging`
- User-facing output via `eventBus.emit()` — see root `CLAUDE.md` for output conventions
- Retry logic via `RetryUtil` from `providers.aws` for AWS calls, `kernel/retry` for anything else (never custom loops)
- Fail fast — let exceptions propagate
- Use `Result<T>` for expected failures; `ObjectStore` throws instead, and `head` returns null for a missing object
- Idempotent where possible (find-or-create pattern)

## Service Consolidation Design

Services are organized by resource, not by operation type:

- **AMIService** — all AMI operations (list, deregister, prune, validate) in one class
- **EMRService** — all EMR operations (create, terminate, find, wait) in one class
- **AwsInfrastructureService** — all VPC infrastructure (create and teardown) in one class. Its network steps are `VpcNetworks` (aws-common). Each teardown step runs under `guardedTeardownStep` (in `VpcNetworks.kt`), which turns an `SdkException`, an `AwsTimeoutException` (every wait that does not converge, raised by `pollUntilOrTimeout`) and an `IllegalStateException` (a wait that ended on a terminal state, such as a failed EMR cluster) into an entry in the `TeardownResult` errors. Any other exception is a defect and propagates; never widen the catch to `Exception`.
- **EC2VpcService** — all VPC resource operations; it delegates the security group half of `VpcService` to **EC2SecurityGroupService** by interface delegation, so callers inject one `VpcService`

## Security Group Rules

- `authorizeSecurityGroupIngress` returns `IngressAuthorization` (`ADDED` / `ALREADY_PRESENT`) and `revokeSecurityGroupIngress` returns `IngressRevocation` (`REMOVED` / `NOT_FOUND`); both describe the group first, and the revoke removes only the one exact permission. Both throw `SecurityGroupNotFoundException` for `InvalidGroup.NotFound`. Every describe runs under `withAwsRetry`.
- The provider emits no event for a rule. `ClusterVpc` and `AwsInfrastructureService` emit `Infra.SecurityGroupRuleConfigured` on `ADDED` (cluster and Packer paths, one `authorizeIngressReported` helper in `ClusterVpc.kt`), and the `ingress` commands emit their own `Event.Ingress` events, so each rule is reported once.
- `SshIngressService` owns the SSH binding (tcp, 22-22). Mock only `VpcService` in its tests; the rule round trips run against LocalStack in `EC2SecurityGroupServiceIntegrationTest`.

## Koin Registration

All services in this package are registered in `AwsServicesModule.kt` (this package); the SDK clients they depend on come from `providers/aws/AwsClientsModule.kt`.

## Testing Rule: LocalStack Integration Tests Are Mandatory

**Any code that makes S3 calls MUST have comprehensive integration tests using LocalStack.** This includes services that use `ObjectStore`, `S3ObjectStore`, or `S3Client` directly.

Do not rely solely on unit tests with mocked `ObjectStore` — mocks cannot catch S3 API behavior differences (e.g., how `ListObjectsV2` handles prefixes, delimiters, and common prefixes vs. object contents).

Integration tests of these adapters live in the owning module's slow tier, `target-aws/src/integrationTest/kotlin/.../services/aws/` (or `aws-common/src/integrationTest/...` for `S3ObjectStore`; LocalStack needs Docker, so these belong in the `integrationTest` source set, not `src/test/`), and follow the pattern in `aws-common`'s `S3ObjectStoreIntegrationTest`:
- Use the JVM-wide `SharedLocalStack` container (`aws-common`'s `localStackFixtures`, for the integration tiers only), and build SDK clients on it with `LocalStackClients`
- Create buckets in `@BeforeAll` with `SharedLocalStack.createBucket`, with class-unique names
- Use `@TestInstance(TestInstance.Lifecycle.PER_CLASS)`
- Test the full behavior end-to-end: upload data, call the service method, assert on results

Services that call S3 indirectly (via `ObjectStore`) also need integration tests — see the root module's `ClusterBackupServiceS3IntegrationTest` as an example of testing a higher-level service against LocalStack. A root test names no SDK type: it binds the AWS clients with `LocalStackAws.awsModule()` (this module's `localStackFixtures`), writes through `SharedLocalStack.localStackObjectStore()`, and reads back with `LocalStackS3`.

## Account compactor

The compactor runs in a pod on every cluster (see `configuration/CLAUDE.md`), not in an AWS service. This package holds only `S3CompactorLeaseSource`, which `AwsServicesModule` binds as the neutral `services/CompactorLeaseSource` port (in `target-api`); root's `ServicesModule` builds `services/CompactorLeaseReader` over the port (the reader and its `CompactorLease` result are provider-neutral). Its `leaseIn` reads `leases/compactor.json` with a client for the account bucket's region (`BucketRegion`); the reader returns `CompactorLease.None`, `Held(record, age)`, or `Unreadable(content)` when the body is not a valid lease. It never writes the lease. It reads through the `:compactor-lease` module's `compactorlease.aws.S3ConditionalObjects`, the only conditional-write port; `S3ObjectStore` has no conditional writes.

## S3 data handling

- **Nothing sets a lifecycle, expiry or retention rule.** `down` only disables the data bucket's request metrics (`teardownDataBucket`); with `--all` it deletes a data bucket only when it is empty (`deleteEmptyBucket`, a `Result` carrying S3's error), and emits `Event.S3.DataBucketKept(bucket, reason)` for one it leaves in place. The IAM policy grants no lifecycle actions.
- **Observability data lives in the account bucket** under the tool-named roots `mimir/`, `loki/`, `tempo/`, `pyroscope/` and `grafana/annotations/<tenant>/`, and the test documents under `reports/<tenant>/<name>-<id>/` (see `configuration/ObservabilityStore`). The instance role's delete deny (`AWSPolicy.Inline.S3AccessWildcard`) covers `grafana/` and `reports/`; the compacted roots are left out because the lease-holding compactor runs with the instance role, and the bucket policy (`S3BucketPolicy`) denies deletes under them to the EMR roles only; it denies no `PutObject`, and `report upload` runs with the operator's credentials. The per-cluster data bucket holds database data (ClickHouse S3 storage, Cassandra artifacts, Spark); the observability stack writes nothing to it.
