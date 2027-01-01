# Test Infrastructure

## Test Tiers

The suite is split into two tiers by source set:

- **Unit tier (`src/test/`, `./gradlew test`)** — fast, no Docker. This is where most tests live.
- **Integration tier (`src/integrationTest/`, `./gradlew integrationTest`)** — slow, Docker-only (TestContainers: LocalStack, K3s, Cassandra, Redis, Postgres). `./gradlew check` runs both.

The boundary is structural: TestContainers, the Fabric8 kubernetes-server-mock, okhttp MockWebServer, and fixed-port socket tests are scoped to `integrationTestImplementation` only, so they will not compile under `src/test/`. Any test needing those must go in `src/integrationTest/` (e.g. `K8sServiceIntegrationTest`, `DockerTest`, the `*IntegrationTest` classes). The patterns below (BaseKoinTest, mocks, assertions) apply to both tiers.

## BaseKoinTest

All tests that need dependency injection should extend `BaseKoinTest`. It extends `NeutralKoinTest`, from the `target-api` test fixtures (`target-api/src/testFixtures/`), and replaces its core modules with the root ones. A test in another module extends `NeutralKoinTest`, whose core is `NeutralTestModules` (the buffered output handler, the recording node output, and an event bus that writes into the handler). The fixtures also hold `InMemoryObjectStore` and `RecordingNodeOutput`. A test function in `testFixtures` has a camelCase name, never a backtick one.

`BaseKoinTest` provides:

- Automatic Koin setup/teardown per test (`@BeforeEach` / `@AfterEach`)
- `tempDir: File` — JUnit `@TempDir` managed temporary directory
- `context: Context` — lazy-loaded test context

### Automatically Mocked Services

`BaseKoinTest.coreTestModules()` provides these mocks out of the box:

| Service | Mock Type |
|---------|-----------|
| `AccountIdentity`, `IamRoles`, `AwsS3BucketService` | Real adapters over mocked STS, IAM and S3 clients (`AwsTestModules.awsModule()`, from the `target-aws` test fixtures) |
| `AWSClientFactory`, `AMIValidator` | Mockito mocks |
| `OutputHandler` | `BufferedOutputHandler` (captures output) |
| `SSHConnectionProvider` | Mock with `MockSSHClient` |
| `RemoteOperationsService` | Mock with no-op implementations |
| `Context`, `ActiveProfile` | Test context with temp directories and the built-in `default` profile; a test that needs another active profile declares `context.copy(activeProfile = ...)` |
| `ProfileFileCheck`, `WorkspaceLocalStateFile`, `WorkspaceBinding`, `AccountDefaultProfile`, `SavedProfiles` | Real readers over the test context's workspace and user directory |
| `ClusterStateManager` | Real, from the production `configurationModule`, over the test context's workspace |
| `ProfileStore`, `ProfileAccess`, `AwsDestinationAccess` | Real store over the test context's profile directory, seeded with `TestProfiles.profile()` (region "us-west-2", email "test@example.com"); the accessors read it at use. Change the profile with `replace` or `update`, never a Koin override |
| `CommandExecutor` | Pass-through implementation |
| `ProcessExit` | Throws `ExitCalled` (an `Error`, so the executor's failure handling lets it out) with the exit code; a test asserts the code on it |

A test that runs the real `DefaultCommandExecutor` builds it with `lifecycleExecutor(koin)` after `declareGateInputs(...)` (both in `services/command/LifecycleExecutor.kt`), which declares the gate inputs the test graph does not bind.

`BaseKoinTest` binds the real `Clock.systemUTC()` and the system `ZoneId`. A logs or tracing command test (and its goldens) loads `TestModules.fixedTimeModule()` in `additionalTestModules()` for a fixed `Clock` (2026-12-19T18:00:00Z) and `America/Los_Angeles`; no other test reads frozen time.

### Adding Test-Specific Mocks

Override `additionalTestModules()` to register mocks for services not in the core set:

```kotlin
class MyCommandTest : BaseKoinTest() {
    private lateinit var mockK8sService: K8sService

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single {
                    mock<K8sService>().also { mockK8sService = it }
                }
            },
        )

    @BeforeEach
    fun setupMocks() {
        mockK8sService = getKoin().get()
        getKoin().get<ClusterStateManager>().replace(testClusterState)
    }
}
```

`ClusterStateManager` is under `configuration/`, so it is never mocked. Seed the state with
`replace(...)` and assert on `load()` after the command runs. To observe each save, wrap the real
manager in a Mockito `spy` whose `update` answer calls `invocation.callRealMethod()` and records
the returned state (see `UpTestFixture.recordSaves`).

**Important:** When a command uses `by inject()` for a service, you MUST provide a mock in `additionalTestModules()` or the test will fail with a Koin resolution error.

## Verifying Output

```kotlin
val outputHandler = getKoin().get<OutputHandler>() as BufferedOutputHandler
command.execute()
val output = outputHandler.messages.joinToString("\n")
assertThat(output).contains("Success")
```

## TestPrompter

`TestPrompter` lives in the `target-api` test fixtures, so every module's tests can script a `Prompter`.

Simulates user input for interactive commands:

```kotlin
override fun additionalTestModules(): List<Module> =
    listOf(
        TestModules.testPrompterModule(
            mapOf(
                "cluster name" to "my-cluster",
                "region" to "us-west-2",
            ),
        ),
    )
```

Features: exact match, partial match (case-insensitive), default fallback, sequential responses, call logging.

```kotlin
val prompter = TestPrompter()
prompter.addSequentialResponses("retry", "first", "second", "third")
assertThat(prompter.wasPromptedFor("cluster name")).isTrue()
```

## Custom AssertJ Assertions

Located in `assertions/` package. Import the custom `assertThat` to use:

```kotlin
import com.rustyrazorblade.easydblab.assertions.assertThat

// AMI assertions
assertThat(ami).hasId("ami-123").hasName("easy-db-lab").isPublic()

// PruneResult assertions
assertThat(result).hasDeletedCount(3).hasKeptCount(2)
```

## Common Test Patterns

### ClusterState Setup
```kotlin
val testControlHost = ClusterHost(
    publicIp = "54.123.45.67", privateIp = "10.0.1.5",
    alias = "control0", availabilityZone = "us-west-2a", instanceId = "i-test123",
)
val testState = ClusterState(
    name = "test-cluster",
    hosts = mapOf(ServerType.Control to listOf(testControlHost)),
)
getKoin().get<ClusterStateManager>().replace(testState)
```

### Exception Testing
```kotlin
assertThatThrownBy { command.execute() }
    .isInstanceOf(IllegalStateException::class.java)
    .hasMessageContaining("No control nodes found")
```

### Argument Capture
```kotlin
val captor = argumentCaptor<String>()
verify(mockService).run(captor.capture())
assertThat(captor.firstValue).isEqualTo("expected-argument")
```

### AWS Without the SDK

A root test names no AWS SDK type: the SDK is not on root's test compile classpath, so such a test does not compile. The SDK rules are `SdkBoundaryRules` (the `aws-common` test fixtures), run by `SdkBoundaryTest` in `aws-common` (with their controls) and in `target-aws`. The `target-aws` test fixtures give root tests what they need in project and plain Kotlin types:

- `AwsSdkStubs`: real SDK failures (`s3Refusal`, `s3Error`, `ec2Failure`, `clientFailure`), and per service (`Ec2`, `S3`, `Iam`, `Emr`) stubs on the mocked clients and readers of the requests sent (`S3.createdBuckets`, `Iam.rolePolicyPuts`, `Ec2.KeyPairs.resourceTaggings`). A stub finds the mocked client in Koin (`AwsSdkStubs.S3.createdBuckets(getKoin())`) or keeps its own (`Ec2.KeyPairs`, which `servedBy` a mocked `AWSClientFactory`); `S3.objectStore(koin)` and `Emr.sparkServiceModule` build the real adapters over them.
- `AwsTestModules.staticCredentialsModule()`: static credentials for a test that builds an SDK client.
- `SharedLocalStack` and `LocalStackAws` (integration tier only: they are in the `localStackFixtures` features of `aws-common` and `target-aws`, which only `integrationTestImplementation` depends on, so a unit test that names them or `LocalStackS3` does not compile): `LocalStackAws.awsModule()` binds the S3, STS and EC2 clients and adapters on LocalStack, `LocalStackAws.compactorLeaseSource` is the S3 lease read on it, and `SharedLocalStack.localStackObjectStore()` is the S3 `ObjectStore` on it. `LocalStackS3` reads and writes buckets and objects (`listKeys`, `getBytes`, `putBytes`, `bucketExists`, `bucketLifecycleRules`, `tagBucket`).
- A failure-classification test throws `FixtureProviderFailure` through `FixtureProviderErrorHandler` (the `target-api` test fixtures); the SDK cases live in `aws-common`'s `AwsErrorHandlerTest`.

A test of an AWS adapter itself, which needs SDK types, belongs in the module that holds the adapter (`aws-common` or `target-aws`).

## Directory Structure

```
src/test/kotlin/com/rustyrazorblade/easydblab/
├── BaseKoinTest.kt          # Root test base class (extends target-api's NeutralKoinTest)
├── TestModules.kt           # Test module factory methods
├── assertions/              # Custom AssertJ assertions
├── commands/                # Command tests (mirrors main)
├── configuration/           # Configuration tests
├── kubernetes/              # K8s tests
├── server/                  # Status cache tests (the REST server itself is tested in src/integrationTest)
├── services/                # Service tests
└── ...
```

The AWS adapters' own tests are in `target-aws/src/test/` and `target-aws/src/integrationTest/` (they extend `AwsKoinTest`), and in `aws-common/src/test/` and `aws-common/src/integrationTest/` for the shared AWS library. The shared AWS fixtures are in `target-aws/src/testFixtures/`: `AwsTestModules`, `AwsSdkStubs`, `TestContextFactory`, `TestProfiles` (the test profile, real profile stores and fixed accessors) and `FakeAccountCapacity`. `SharedLocalStack`, `LocalStackS3` and `LocalStackClients` are in `aws-common/src/localStackFixtures/`, and `LocalStackAws` in `target-aws/src/localStackFixtures/`, for the integration tiers only. `architecture/NoHostPortForwarderTest` (integration tier, in root, `aws-common` and `target-aws`, on the shared `HostPortForwarderRule` in `aws-common`'s `localStackFixtures`; root's holds the controls) fails a class that calls `Testcontainers.exposeHostPorts` or a container's `withAccessToHost`.

## K3s TestContainers Configuration

The `K8sServiceIntegrationTest` runs K3s inside Docker via TestContainers. This requires special container configuration to work in nested container environments (e.g., CI runners):

- **`withPrivilegedMode(true)`** — K3s needs full privileges to manage its own containers and networking.
- **`withCgroupnsMode("host")`** — The host uses cgroup v2. Without sharing the host cgroup namespace, K3s fails during "Node controller sync" because it can't properly manage cgroup hierarchies for its internal containers.
- **`withEnv("K3S_SNAPSHOTTER", "native")`** — In nested container environments, the default overlayfs snapshotter can fail because the outer container's filesystem may already be an overlay. The native snapshotter avoids this by using simple file copies instead.
- **`withLogConsumer(Slf4jLogConsumer(...))`** — Forwards K3s container logs to SLF4J for debugging startup failures.

If K3s fails to start with `ContainerLaunchException` inside a nested container environment (e.g. CI), ensure the outer container is configured with `--privileged`, `--cgroupns=host`, and `/sys/fs/cgroup` mounted read-write.

**Every test K3s runs on embedded etcd**, from the datastore drop-in (`SharedK3s.DATASTORE_DROP_IN`) read out of `start-k3s-server.sh`, as a cluster's K3s does.  The shared cluster and every `SharedK3s.newContainer()` get it; a test that builds its own K3s container uses `newContainer`, not `K3sContainer(...)` directly. K3s's default kine over sqlite can drop a watch event: its poll moves past a revision gap after a second, and a row that commits into the gap later never reaches a watcher. On kine, CI saw a watch miss a Node delete and a ServiceAccount create. Only a test that needs kine itself opts out with `newContainer(embeddedEtcd = false)`.

**Test setup and teardown wait with direct GETs, not a watch.** A wait that only prepares the state under test (a Node deleted, a ServiceAccount created) polls with `pollUntil` and, on a timeout, reports the object's direct state.  Do not use fabric8's `waitUntilCondition`, `waitUntilReady` or `informOnCondition` for them: each waits on a watch.  Use `SharedK3s.awaitNodeGone` or `SharedK3s.deleteNodeAndAwaitGone` for a Node, `SharedK3s.awaitServiceAccount` for a ServiceAccount, `DirectReadWait.awaitPod` or `awaitPods` for pods, and `DirectReadWait.await` for anything else. A wait on the behaviour under test goes through the code under test (for example, `NodeWatcher`'s futures).

## Test Data Quality

**Never assert specific content from real kit files in behaviour tests.** Kit YAML files evolve — commands get added, removed, or renamed. Tests that check `assertThat(output).contains("presto start")` or `assertThat(output).contains("clickhouse backup")` will break whenever a kit changes, even though the code under test is correct.

**Rule**: Tests that verify *rendering logic* (formatting, ordering, labels, annotations) must use synthetic data — a `KitConfig` constructed inline, a hand-crafted `Set<String>` of script names, a `List<Pair<String, String>>` of annotated commands. Only tests verifying that a specific kit's *metadata* (name, version, description, endpoints, args) is correctly parsed may read real kit files.

**Ordering assertions belong on the data, not the rendered output.** If a list should be sorted, assert on the `List<String>` of names directly (e.g. via `buildCommandList()`), not by searching for strings in a rendered block of text.

## Key Rules

- **Always** use AssertJ assertions (`assertThat`), not JUnit assertions
- **Always** extend `BaseKoinTest` for tests needing DI
- **Always** use `@TempDir` for temporary directories
- **Never mock `TemplateService`** — always use the real instance (`single { TemplateService(get()) }`, over the `ClusterStateManager`). It only reads classpath resources and does string substitution with no external side effects.
- **Never mock** any of the classes under `src/main/kotlin/com/rustyrazorblade/easydblab/configuration`
- Use `mockito-kotlin` for mocking (`mock<T>()`, `whenever()`, `verify()`)
- See [docs/development/testing.md](../../../../docs/development/testing.md) for the full testing guide
- Aim to mock as minimally as possible.  I want to hit real code in tests as much as possible.
- Prefer using LocalStack over mocking AWS services.  The more code that hits all the code paths the better.
- Test the K8 configurations with TestContainers, not mocking.
- **K8s integration tests build the real `K8sClientProvider` from the K3s container's kubeconfig** with `WorkspaceK8s.provider(kubeConfigYaml)` (`src/integrationTest/.../WorkspaceK8s.kt`): it writes the kubeconfig into a temp workspace and binds the provider to it through `Context`, as a command gets it. Never `mock<K8sClientProvider>()`.
- **All K8s manifest builders MUST be tested.** The apply and image pull tests run in `K8sServiceIntegrationTest` on K3s TestContainers. The no-database-resource-limits and Recreate-strategy rules, and `collectAllResources()`, are in `K8sManifestRulesTest` (unit tier). See `configuration/CLAUDE.md` for the full requirements.
