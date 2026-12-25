Every test task applies its control from the design's Test plan, sees the test fail, and reverts the control.

## 1. Kit-ref arg model
- [x] 1.1 (mechanical) Add `prefix` and `endpointMatch` (enum `EndpointMatch { ALL, ANY }`, YAML `endpoint-match`) to `KitArgSpec`, with KDoc.
- [x] 1.2 (judgement) Replace `KitConfig.kitRefArg` with `kitRefArgs`. Add the init checks for prefix format, reserved prefixes, uniqueness and at most one TARGET. Update all callers.
- [x] 1.3 (mechanical) Add constants for the default prefix and the reserved prefixes to `Constants.Kit`.
- [x] 1.4 (mechanical) KitConfigTest cases from the Test plan.

## 2. Endpoint vars
- [x] 2.1 (mechanical) Add `EndpointType.OPENSEARCH` (`opensearch`) and the optional `datacenter` field to `KitEndpoint`.
- [x] 2.2 (judgement) Add `services/EndpointVars.kt` (D2). Change `toTargetVars` to `toVars(prefix, addresses, sqlCap)` on top of it.
- [x] 2.3 (mechanical) Make `DefaultKitEndpointResolver.varsAt` pass every served address.
- [x] 2.4 (mechanical) EndpointVarsTest, KitEndpointConfigTest and KitEndpointResolverTest cases.

## 3. Endpoint match and naming
- [x] 3.1 (judgement) Make `KitRefTargetValidator` honour ANY, validate every non-blank kit-ref arg, and check reserved values through `KitRef.Reserved.endpointType` (no capabilities).
- [x] 3.2 (mechanical) Make `KitInstallCommand.resolveInstanceName` use the TARGET-prefixed arg. Apply `requireNamedKitValues` to every kit-ref value.
- [x] 3.3 (mechanical) KitRefTargetValidatorTest and KitInstallCommandTest cases, including the two writes-nothing tests.

## 4. Reserved values, the port and the shared Cassandra rule
- [x] 4.1 (mechanical) target-api `configuration/ClusterDatastores.kt` (D5), with KDoc.
- [x] 4.2 (judgement) target-api `configuration/BuiltInCassandra.kt` (D7), port from `Constants.NodeTuning.CASSANDRA_NATIVE_PORT`. Move `CqlSessionService`'s host/DC lookup onto `builtInCqlContact()`. Cross-reference its KDoc with the `Ec2Snitch` line in `WriteConfig.kt`. Use `ReservedDatastore.CASSANDRA.wireName` in `cassandra start` / `stop` for the running-workload name.
- [x] 4.3 (mechanical) Bug fix (D7): make `commands/cassandra/Restart.kt` add `ReservedDatastore.CASSANDRA.wireName` to `runningKits` after the node restarts succeed. Add the two `RestartTest` cases on a real `ClusterStateManager` (`@TempDir` state.json) and a hand-written `CassandraService` fake (D7 Test plan).
- [x] 4.4 (mechanical) Move `requireKitName` and `listsExactly` from `commands/KitName.kt` to `services/KitName.kt` and `KitNameTest` to the `services` test package; update the six callers' imports. Apply the PackageBoundaryTest cycle control (D4).
- [x] 4.5 (judgement) Root `services/KitRef.kt`. Add `requireInstallableKitName` (plain rule plus reserved names in any case) and call it only from kit install (`kit/Install.kt`, `KitInstallCommand.requireNamedKitValues`) and `KitRef.parse`. Cleanup, uninstall and create-pvs keep `requireKitName`. Add `CleanupTest.cleanupCassandraStillRuns` (D4).
- [x] 4.6 (judgement) Root `services/KitRefVars.kt` (D6), bound in Koin. Make `KitRunnerCommand.buildAugmentedEnv` call it. Add `remedy` to `TargetEndpointNotServedException` and `Event.Kit.TargetNotServed` (and its display string and `events/CLAUDE.md` if it lists fields).
- [x] 4.7 (judgement) target-aws `AwsClusterDatastores` (D8). Bind it in `AwsServicesModule`.
- [x] 4.8 (mechanical) KitNameTest, KitRefVarsTest, KitRunnerCommandEnvironmentTest, BuiltInCassandraTest and AwsClusterDatastoresTest cases.

## 5. Helm step wait and timeout
- [x] 5.1 (mechanical) Add `wait` and `timeout` to `InstallStep.Helm` (D10), pass them from `WorkloadStepExecutor`, and make `HelmService` add `--timeout` whenever it is set.
- [x] 5.2 (mechanical) KitConfigTest, WorkloadStepExecutorTest and HelmServiceTest cases (including `waitWithoutTimeoutPassesWaitAlone`).

## 6. Capabilities and kits
- [x] 6.1 (mechanical) Make `KitCapability.commandEntry` return null for unknown types, and have KitInfo list them. Add KitInfoTest.
- [x] 6.2 (judgement) Read ferrosa's CQL datacenter from a live `system.local` and add `datacenter:` to the cql endpoint in `kits/ferrosa/kit.yaml`. If it cannot be read, leave the field unset and note that in the PR. Read on a live cluster: ferrosa's `system.local` `data_center` is the cluster's region (its peers are the same; the rack is `rack1`), so a fixed value in `kit.yaml` would be wrong in other regions, and `datacenter:` stays unset.
- [x] 6.3 (mechanical) Show a `kit install` refusal as its message alone: emit `Event.Install.Refused` and throw `CommandFailedException`, so the reporter adds no exception-class line. Add a test of the exact output text.
- [x] 6.4 (mechanical) Review round 4: the built-in Cassandra lookup returns `Unavailable` when the state records no region; a missing target `kit.yaml` fails a non-teardown phase; cleanup's restore steps run after a failed delete and the script keeps the delete's status. Each has a test and a control.
- [x] 6.5 (mechanical) Review round 5: `builtInCqlContact` and `BuiltInCassandra.datastore` share one lookup (`builtInCqlLookup`); `cassandra stop` counts a node whose probe fails as still running; the DNS-label refusal suggests a rename; a missing or unreadable target `kit.yaml` is shown as `Kit.TargetUnusable` with no exception-class prefix. Each has a test and a control.

## 7. Docs
- [x] 7.1 (mechanical) `docs/development/kits.md`: document `prefix`, `endpoint-match`, the reserved values (and that Cassandra must be started on every db node), the CQL/OpenSearch rows in the TARGET_* table, and the helm step's `wait` / `timeout`.
- [x] 7.2 (mechanical) Update `src/main/kotlin/.../services/CLAUDE.md` or `commands/CLAUDE.md` where they describe kit-ref injection, to name `KitRefVars`. In the root `CLAUDE.md` workspace-file rule, change `requireKitName` (`commands/KitName.kt`) to `services/KitName.kt`.
