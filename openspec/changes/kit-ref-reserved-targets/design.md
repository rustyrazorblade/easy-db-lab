## Context

Kit-ref targeting today works like this:
- `KitConfig.kitRefArg` holds one arg.
- `KitRefTargetValidator` checks the capability and every listed endpoint type.
- `KitEndpointResolver.resolveTargetVars` reads the target kit's `kit.yaml` and maps each endpoint through `KitEndpoint.toTargetVars`, which hardcodes the `TARGET_` prefix and passes only `found.addresses.firstOrNull()` (`KitEndpointResolver.kt:86`). `cql` and `https` produce no vars (`KitConfig.kt:167`).
- `KitRunnerCommand.buildAugmentedEnv` (`KitRunnerCommand.kt:157-186`, a 564-line class) does the injection. It reads the recorded value from `kit-resolved-args.env` and checks it with `requireKitName`.
- `InstallStep.Helm` (`InstallStep.kt:17-26`) has no `wait` or `timeout`, so `WorkloadStepExecutor` (`:152-167`) calls `HelmService.upgradeInstall` with its defaults: no `--wait` and, because `HelmService.kt:72` adds `--timeout` only with `--wait`, helm's own 5m default for hooks. kaml is strict, so a `timeout:` key in a kit.yaml fails the load today.

The temporal kit needs `--target` (persistence: postgresql OR cql) and `--visibility` (postgresql or OpenSearch). It also needs two sources that are not kits: the built-in Cassandra, whose hosts are the db nodes in state.json, and the AWS OpenSearch domain (`ClusterState.openSearchDomain`, an extension in target-aws). Its chart's schema hook Job can outlast 5 minutes against a large Cassandra cluster.

## Goals / Non-Goals

Goals:
- Many kit-ref args per kit, each with its own var prefix.
- Reserved values that the provider resolves.
- CQL and OpenSearch vars, built in one place.
- A helm step that can wait and set its timeout.
- No AWS types in root.

Non-goals:
- Declarative cross-arg rules (for example, "visibility is required when the target is CQL"). The consuming kit enforces such rules itself.
- Fixing the stale VictoriaMetrics wording in other specs.

## Decisions

### D1. Kit-ref args become a list
- `KitConfig.kitRefArgs: List<KitArgSpec>` replaces `kitRefArg`. `KitArgSpec` gains `prefix: String = "TARGET"` and `endpointMatch: EndpointMatch = ALL` (YAML `endpoint-match: all|any`).
- Parse-time rules, which fail the kit load with `Event.Kit.LoadFailed`:
  - The prefix matches `[A-Z][A-Z0-9]*`.
  - The prefix is not `STORE`, `KIT` or `CLUSTER`.
  - Prefixes are unique within the kit.
  - At most one arg has prefix `TARGET`.
- The instance dir is `<kit>-<value of the TARGET-prefixed arg>`. A kit with no TARGET arg keeps the kit name. This keeps the existing naming for every current kit.

### D2. One var builder, `EndpointVars`
`services/EndpointVars.kt` is the only code that names a `<P>_*` var. It has one function per endpoint family: `jdbc`, `pg`, `mysql`, `http`, `native`, `kafka`, `cql(prefix, hosts, port, datacenter)` and `openSearch(prefix, url, signing, region)`.
- `KitEndpoint.toTargetVars(ip, sqlCap)` becomes `toVars(prefix, addresses, sqlCap)`, with exhaustive matching, and calls `EndpointVars`. The names are unchanged when the prefix is `TARGET`.
- CQL: `<P>_CQL_HOSTS` is every address, sorted and joined with commas. `<P>_CQL_PORT` is the port. `<P>_CQL_DATACENTER` is omitted when the datacenter is blank.
- OPENSEARCH: `<P>_OPENSEARCH_URL` is `scheme://host:port` (scheme default `http`). SIGNING and REGION are empty for kit endpoints.
- HTTPS still injects nothing. Single-address types keep using the first address.
- `DefaultKitEndpointResolver.varsAt` passes every served address (`found.addresses`), not `firstOrNull()`.
- The reserved path (D6) builds its vars through the same `EndpointVars.cql` / `openSearch`, so a reserved `cassandra` and a kit `cql` endpoint cannot drift.

### D3. Endpoint match
`KitRefTargetValidator` with `ALL` keeps today's behaviour. With `ANY`, the target must declare at least one of the listed types. The message names all of them: "Target kit 'X' has none of the endpoints (postgresql, cql) required by temporal --target". The validator runs for every kit-ref arg with a non-blank value. The resolver injects vars for every endpoint the target serves, as today.

### D4. Reserved kit-ref values
A sealed `KitRef` (root, `services/KitRef.kt`) is parsed from the raw value:
- `Reserved(ReservedDatastore.CASSANDRA | OPENSEARCH)` for the exact lowercase strings `cassandra` and `opensearch`.
- `Installed(name)` for anything else; the name is checked with `requireInstallableKitName`.

`requireKitName` and `listsExactly` move from `commands/KitName.kt` to `services/KitName.kt`, unchanged. The new `requireInstallableKitName` sits beside them. Left in `commands/`, `services/KitRef.kt` calling it would make `services` depend on `commands`, which already depends on `services`: a package cycle that `PackageBoundaryTest`'s no-cycles rule refuses. The callers (Cleanup, KitInstallCommand, KitRunnerCommand, PlatformCreatePvs, kit Install and Uninstall) change their import; kit Install and KitInstallCommand also switch to `requireInstallableKitName` (below).
- `KitRef.Reserved.endpointType` (CASSANDRA → `CQL`, OPENSEARCH → `OPENSEARCH`) is the one map from a reserved name to its endpoint type. The validator and the resolver both read it.

`requireKitName` stays the plain kit-name rule. `requireInstallableKitName` applies it and then refuses the reserved names in any case (`Cassandra`, `OPENSEARCH`), with "Invalid kit name 'cassandra': reserved for the cluster's built-in datastore". A case-insensitive file system would otherwise open a `Cassandra` dir for `cassandra`. The reserved refusal applies at exactly these points (owner decision, adv3-1):
- Kit install: `kit install --kit <name>` (`commands/kit/Install.kt`), and `KitInstallCommand.requireNamedKitValues` for each non-blank kit-ref and extension value, which parses a kit-ref value through `KitRef` first, so lowercase `cassandra` is reserved and `Cassandra` is refused.
- Kit install of a kit whose own name is reserved: `KitInstallCommand.requireNamedKitValues` checks `config.name`, so a kit source holding a kit called `cassandra` or `OpenSearch` cannot shadow, or hide, the reserved target. No packaged kit uses these names.
- Kit-ref resolution: `KitRef.parse` for `Installed`, which `KitRunnerCommand` calls on the recorded value before it touches the filesystem.

`cleanup --kit`, `kit uninstall` and `platform create-pvs` keep the plain `requireKitName`. `cleanup --kit cassandra` therefore still clears the built-in Cassandra's data on each db node (`Cleanup.kt`), but it never deletes `/mnt/db1/cassandra` or its `logs` directory (`Constants.Cassandra.LOGS_DIR_NAME`). It deletes everything in the data directory except `logs`, and everything inside `logs`. The otel-collector mounts `logs` as a `DirectoryOrCreate` hostPath: a deleted directory leaves a running collector on the old inode, so the logs stop reaching Loki, and a restarted collector makes it again owned by root, so `cassandra start` cannot open `gc.log`. Both directories then get `Constants.Cassandra.DATA_DIR_OWNER` (`cassandra:cassandra`) and `DATA_DIR_MODE` (`755`). Cleanup then makes every directory `setup_instance.sh` makes inside the data directory again, with the same owner and mode: `artifacts` (777), `tmp` (root, 777), `stress` (`ubuntu:ubuntu`) and the cassandra-owned `import`, `logs/sidecar`, `saved_caches` and `profiles`. The list is `services/CassandraDataLayout`. The script is a plain shell resource that cannot read it, so `CassandraDataLayoutTest` models the script's `mkdir`, `chown` and `chmod` lines and fails when the script and the list differ. Only the exact name `cassandra` does this; `cleanup` does not refuse to run while Cassandra runs.

`requireInstallableKitName` also requires a DNS-1123 label (issue 1406): lowercase letters, digits and `-`, starting with a letter, ending with a letter or digit, at most 53 characters (`Constants.Kit.INSTANCE_NAME_PATTERN` and `INSTANCE_NAME_MAX_LENGTH`), because kits name K8s objects and Helm releases after the instance, and the API server and Helm refuse anything else late, at the manifest or helm step. It runs after the reserved check, so `Cassandra` still gets the reserved message. It applies at the same points as the reserved refusal, and once more to the composed instance name in `KitInstallCommand.resolveInstanceName`: `<kit>-<target>` or `<kit>-<extension>` can pass part by part and still exceed 53 characters. Cleanup, uninstall and create-pvs keep the plain rule, so a directory an earlier release installed as `My_Kit` stays removable. Every packaged kit name and default instance name is a DNS label (`BuiltinKitNameTest`).

The validator checks the reserved endpoint type against the arg's `endpoints` and match rule. A reserved value has no capabilities, so an arg that requires a `capability` fails for it. `sysbench --target cassandra` fails at install, because sysbench needs `postgresql`. The validator does not ask the port whether the datastore is up; as for a kit target, availability is checked at each phase.

### D5. Provider-neutral port `ClusterDatastores` (target-api)
```kotlin
fun interface ClusterDatastores {
    fun resolve(state: ClusterState, datastore: ReservedDatastore): ClusterDatastore
}
enum class ReservedDatastore(val wireName: String) { CASSANDRA("cassandra"), OPENSEARCH("opensearch") }
sealed interface ClusterDatastore {
    data class Cql(val hosts: List<String>, val port: Int, val datacenter: String) : ClusterDatastore
    data class OpenSearch(val url: String, val signing: String, val region: String) : ClusterDatastore
    data class Unavailable(val reason: String, val remedy: String) : ClusterDatastore
}
```
This follows `KitStore` / `S3KitStore`. There is no `NONE` default: the AWS target is the only binding, and tests use a lambda fake.
- `signing` is an opaque, provider-defined token. AWS sets `aws-sigv4`, and an empty value means no signing.
- `Unavailable` maps to `TargetEndpointNotServedException(target = wireName, endpoint = endpoint type wire name, reason, remedy)`, which becomes `Event.Kit.TargetNotServed`. The event gains a `remedy` field. For a kit target the remedy is today's "Start it with '<kit> start' and check it with '<kit> status'"; for a reserved target it is `Unavailable.remedy`.
- A non-teardown phase raises it. A teardown phase omits the vars and never calls the port, as with today's `UnservedEndpoints.OMIT`.

### D6. `KitRefVars` service (root, zoom-out decision)
`services/KitRefVars.kt` turns a kit's kit-ref args into vars: `resolve(config, resolvedArgs, state, unserved): Map<String, String>`. It composes `KitRef`, `KitEndpointResolver`, `ClusterDatastores` and `EndpointVars`. For each kit-ref arg:
- A blank or absent value injects nothing and calls nothing.
- `Installed` goes through `KitEndpointResolver` with the arg's prefix.
- `Reserved` goes through `ClusterDatastores`. Cql and OpenSearch go through `EndpointVars`; Unavailable throws, unless `unserved` is OMIT.

`KitRunnerCommand.buildAugmentedEnv` calls it once and keeps only the env layering. Bound in Koin next to `KitEndpointResolver`.

### D7. Built-in Cassandra rule, shared (target-api)
`configuration/BuiltInCassandra.kt` holds the one rule for reaching the db nodes' Cassandra:
- `ClusterState.builtInCqlContact(): CqlContact?` returns the db hosts' private IPs, sorted, and `datacenter = region()`, or null with no db hosts. The DC follows the snitch that `WriteConfig` picks, which names the DC after the region. `CqlSessionService.getOrCreateSession` (`CqlSessionService.kt:79-94`) uses it in place of its own copy.
- `BuiltInCassandra.datastore(state): ClusterDatastore` returns:
  - Unavailable("no db nodes in this cluster") with no db hosts.
  - Unavailable("Cassandra is not running", remedy "run 'cassandra start'") unless `ReservedDatastore.CASSANDRA.wireName` is in `state.runningKits`. `cassandra start` adds it (`Start.kt:108`) and `cassandra stop` removes it when no db node runs Cassandra (`Stop.kt:60`); both use the enum's wire name in place of the literal. Db nodes that run ClickHouse or ferrosa, or a stopped Cassandra, are therefore refused before a phase dials a dead 9042.
  - Cql(hosts, `Constants.NodeTuning.CASSANDRA_NATIVE_PORT`, region) otherwise. The port is the existing target-api constant (the one the node firewall rules use), not a literal.
- Bug fixed in this change: `cassandra restart` (`Restart.kt:33-41`) calls `cassandraService.restart` on each node, which starts a stopped Cassandra, but never adds the running-workload entry. After `cassandra stop` then `cassandra restart`, Cassandra runs and the gate refuses it. `Restart` adds `ReservedDatastore.CASSANDRA.wireName` to `runningKits` once the node restarts succeed (the set makes a repeat a no-op). It then fires the post-start kit hooks, as `cassandra start` does.
- The DC rule holds only because `cassandra write-config` sets `Ec2Snitch` (`WriteConfig.kt:70`), which names the DC after the region. The KDoc of `builtInCqlContact` and the comment on that `WriteConfig` line point at each other, so a snitch change finds the DC rule.

### D8. AWS adapter `AwsClusterDatastores` (target-aws)
- CASSANDRA delegates to `BuiltInCassandra.datastore(state)`.
- OPENSEARCH uses `state.openSearchDomain`:
  - No domain: Unavailable("no OpenSearch domain", remedy "Run 'opensearch start' (or create the cluster with 'init --opensearch.enable')").
  - A null endpoint: Unavailable("OpenSearch domain <name> has no endpoint yet (state <s>)", remedy "wait, then run 'opensearch status' to refresh it"). `OpenSearchStatus.kt:94` is the command that writes a refreshed endpoint to the state.
  - Otherwise `https://<endpoint>:443`, signing `aws-sigv4` and region `state.region()`. The domain is a VPC domain with enforced HTTPS and a `Principal *` access policy, so SigV4 with node credentials authorises.
- Binding: `single<ClusterDatastores> { AwsClusterDatastores() }` in `AwsServicesModule`. Root resolves `ClusterDatastores` from Koin and has no AWS imports.

### D9. Capabilities with no command
`KitCapability.commandEntry` returns null for a type that has no command. `KitInfo` lists such a capability by type. This matches the kit-capabilities rule that unrecognised capability types are ignored.

### D10. Helm step `wait` and `timeout`
`InstallStep.Helm` gains `wait: Boolean = false` and `timeout: String? = null`. `WorkloadStepExecutor` passes both (timeout interpolated). `HelmService.upgradeInstall` takes `timeout: String? = null` (today `String = "5m"`) and adds `--timeout <t>` whenever it is set, with or without `--wait`, because helm applies `--timeout` to hooks either way. A null timeout adds nothing, so current kits are unchanged. `WorkloadStepExecutor` is the only main caller, and it passes no `wait` today.

## Alternatives considered

- A synthetic built-in `cassandra` kit dir in the workspace: rejected. It fakes an installed kit and still needs the provider's DC rule.
- Two ports, one per datastore: rejected. Owner decision 4 asks for one port.
- Putting AWS OpenSearch resolution in root through `openSearchDomain`: rejected. That extension is in target-aws.
- Keeping the reserved path inside `KitRunnerCommand`: rejected (zoom-out, D6). Four round-1 findings (duplicated var names, untested prefix routing, the Cassandra gate, the blank-arg skip) sat on that one private method of a 564-line command, testable only through the command harness. A service gives them one owner and a direct test surface.
- A `vars-prefix` on every arg: rejected; nothing needs it.
- A declarative `required-if` for `--visibility`: deferred; the temporal kit enforces it at start.

## Risks / Trade-offs

- Ferrosa's CQL datacenter is unknown until read from a live `system.local`. Until then CQL_DATACENTER is omitted for ferrosa.
- The built-in Cassandra gate trusts `runningKits` and does not probe liveness: "running" means `cassandra` is in `runningKits`. A Cassandra started outside the CLI is refused; `cassandra start` or `cassandra restart` records it.
- `builtInCqlContact` lists every db node, and the gate records Cassandra as running after a partial `cassandra start --hosts db0`. A consumer that sizes its replication factor from the host count (temporal does) then gets more replicas than live nodes, and quorum writes fail. The docs (task 7.1) and the temporal README state that Cassandra must run on every db node. No per-node probe is added.

## Test plan

Every test names its control: the code change that must make it fail. The implementer applies the control, sees the test fail, then reverts it.

### Unit tier (`./gradlew test`, CI)

Kit model (`KitConfigTest`):
- `kitRefArgsParsePrefixAndEndpointMatch`. Control: drop the `prefix` mapping; the parsed prefix is TARGET.
- `rejectsInvalidKitRefPrefix`, parameterized over `visibility` (lowercase), `1X` (leading digit), `V-1` (dash), `STORE`, `KIT`, `CLUSTER`. Control: remove the format check, then the reserved-prefix check; the matching rows load.
- `rejectsDuplicateKitRefPrefix` and `rejectsTwoTargetPrefixedArgs`. Control: remove the uniqueness check; the load succeeds.
- `helmStepParsesWaitAndTimeout` loads a kit.yaml with `wait: true` and `timeout: 15m`. Control: remove the two fields; strict kaml fails the load.

Var building (`EndpointVarsTest`, `KitEndpointConfigTest`):
- `cqlEndpointEmitsSortedHostsPortDatacenter`: addresses `10.0.1.6, 10.0.1.5` give `TARGET_CQL_HOSTS=10.0.1.5,10.0.1.6`. Control: drop the sort.
- `cqlBlankDatacenterOmitsVar`. Control: always emit the key.
- `opensearchEndpointEmitsUrlAndEmptySigning` (`http://<ip>:30920`, SIGNING and REGION present and empty). Control: map OPENSEARCH to emptyMap.
- `prefixAppliesToPgVars`: `VISIBILITY_PG_HOST` present and no `TARGET_PG_HOST`. Control: hardcode `TARGET_`.
- `httpsStillEmitsNothing`, a regression guard. Control: give HTTPS a mapping.
- `reservedAndKitCqlShareKeys`: `EndpointVars.cql` for a reserved Cql and `toVars` for a kit cql endpoint with the same hosts, port and DC give equal maps. Control: build the reserved vars by hand with `CQL_HOST` in place of `CQL_HOSTS`.

Resolver (`KitEndpointResolverTest`):
- `cqlTargetServedOnTwoNodesInjectsBothHostsSorted`: the served lookup returns two addresses, unsorted. Control: restore `firstOrNull()`; then remove the sort.

Validator (`KitRefTargetValidatorTest`):
- `anyMatchAcceptsCqlOnlyTarget` and `anyMatchRejectsTargetWithNoneAndNamesAll`. Control: treat ANY as ALL.
- `reservedCassandraRejectedWhenArgNeedsPostgresql`. Control: skip the type check for reserved values.
- `reservedValueFailsArgWithCapability`. Control: treat a reserved value as having every capability.

Names (`KitNameTest`):
- `installableRejectsReservedNames`: `requireInstallableKitName`, parameterized over `cassandra`, `opensearch`, `Cassandra`, `OPENSEARCH`. Control: remove the reserved check; then make it case-sensitive (the uppercase rows pass).
- `plainRuleAcceptsReservedNames`: `requireKitName("cassandra")` returns the name. Control: put the reserved check in `requireKitName`.
- `kitRefParsesOnlyExactLowercaseAsReserved`: `Cassandra` parses as `Installed` and is then refused by `requireInstallableKitName`. Control: parse case-insensitively.

Cleanup (root `CleanupTest`, existing seam: the `RemoteOperationsService` mock with `argumentCaptor`, as for remote CLI calls):
- `cleanupRemakesOnlyTheCassandraDirectory` (a table): two db hosts; for `cassandra` the captured command, one per db host, empties `/mnt/db1/cassandra` except `logs` and empties `logs`, then gives both `cassandra:cassandra` and `755`; `cassandraCleanupKeepsTheDirectoryAndItsLogsDirectory` checks that every deleting step has `-mindepth 1` and none deletes either directory, and `cassandraCleanupRemakesEveryDirectorySetupInstanceMakes` checks that the command leaves the same tree, owners and modes as `setup_instance.sh`; for `Cassandra`, `cassandra-flight` and `opensearch` it is the delete alone, and the command does not throw. The assertion is on the path the command builds from the kit name, not on a stubbed value. Control: call `requireInstallableKitName` in `Cleanup`; the case throws and captures nothing.

Kit-ref vars (`KitRefVarsTest`, a lambda `ClusterDatastores` fake and two fixture kits in a `@TempDir` workspace):
- `reservedCqlInjectsPrefixedCqlVars`. Control: return emptyMap for `Reserved`.
- `reservedOpenSearchInjectsUrlSigningRegion`. Control: drop the OpenSearch branch.
- `twoArgsEachInjectOnlyTheirOwnPrefix`: `--target pgA --visibility pgB`; TARGET_PG_HOST is A's IP, VISIBILITY_PG_HOST is B's, and no key from one arg carries the other's prefix. Control: resolve every arg with prefix TARGET.
- `blankOptionalArgInjectsNothingAndCallsNothing`: the fake fails the test if called. Control: drop the blank skip.
- `reservedUnavailableThrowsNotServedWithRemedy`. Control: map Unavailable to emptyMap.
- `installedTargetNotServedCarriesStartRemedy`: an installed kit whose endpoint is unserved throws with remedy "Start it with '<kit> start' and check it with '<kit> status'". Control: pass a blank remedy for kit targets.
- `teardownOmitsReservedVarsWithoutCallingPort`. Control: call the port in OMIT mode with a fake that returns Unavailable.

Command level:
- `KitRunnerCommandEnvironmentTest.reservedTargetVarsReachPhaseScript`: a fake port returning Cql; the script env holds `TARGET_CQL_HOSTS`. Control: skip the `KitRefVars` call.
- `KitRunnerCommandEnvironmentTest.reservedUnavailableEmitsTargetNotServed`: event with `remedy`, non-zero exit, script not run. Control: catch and ignore the exception.
- `KitRunnerCommandEnvironmentTest.recordedTraversalStillRejected` (`TARGET=../x`), a regression guard. Control: bypass `requireKitName` for non-reserved values.
- `KitInstallCommandTest.instanceNamedAfterTargetPrefixedArgOnly`: `--target cassandra --visibility postgres` gives `temporal-cassandra`. Control: name after the first kit-ref arg, declared visibility-first.
- `KitInstallCommandTest.onlyNonTargetKitRefArgKeepsKitName`: a kit whose only kit-ref arg has prefix VISIBILITY installs as the kit name. Control: name after the first kit-ref arg whatever its prefix.
- `KitInstallCommandTest.secondKitRefArgIsValidated`: `--visibility` naming a kit with neither listed endpoint fails. Control: validate only the first kit-ref arg.
- `KitInstallCommandTest.reservedTypeMismatchWritesNothing`: `sysbench --target cassandra` fails, and the workspace has no `sysbench-cassandra` dir and no resolved-args file. Control: run the validator after `renderAndWrite`.
- `KitInstallCommandTest.reservedKitNameWritesNothing`: `--from <tpl> --kit cassandra` fails and the workspace has no `cassandra` dir. Control: check the name after the copy.
- `KitInfoTest.nonCommandCapabilityListed` (`type: temporal`). Control: restore the `error()` in `commandEntry`.

Helm step (`WorkloadStepExecutorTest`, `HelmServiceTest`):
- `helmStepPassesWaitAndTimeout`: a parsed step with `wait: true, timeout: ${T}` reaches `upgradeInstall` with `wait = true, timeout = "15m"` (interpolated). Control: drop the passthrough.
- `HelmServiceTest.timeoutWithoutWaitStillPassesTimeout`: args hold `--timeout 15m` and no `--wait`. Control: restore the `if (wait)` guard around `--timeout`.
- `HelmServiceTest.nullTimeoutAddsNothing`, a regression guard for current kits. Control: default the timeout to `5m`.
- `HelmServiceTest.waitWithoutTimeoutPassesWaitAlone`: args hold `--wait` and no `--timeout`. Control: keep the old `"5m"` default.

Built-in Cassandra (target-api `BuiltInCassandraTest`):
- `contactIsSortedPrivateIpsAndRegionDc`. Control: use public IPs.
- `notRunningIsUnavailableWithStartRemedy`: db hosts present, `runningKits` empty. Control: drop the `runningKits` check.
- `noDbHostsIsUnavailable`. Control: return Cql with an empty list.
- `runningGivesCqlOn9042`. Control: change the port.

Restart (root `RestartTest`, existing file). The two cases bind a real `ClusterStateManager` on a `@TempDir` `state.json` in place of today's Mockito mock, and a hand-written `CassandraService` fake in place of the mock, because Mockito cannot reliably stub a Kotlin `Result` (the `TeardownBackupServiceTest` fake pattern). Each case reloads the state from disk and asserts on it; neither uses `verify`.
- `restartFromStoppedRecordsCassandraRunning`: the state file starts with `runningKits` empty and the fake's `restart` succeeds for every host; the reloaded state's `runningKits` holds `cassandra`. Control: drop the `addRunningWorkload` call.
- `failedRestartRecordsNothing`: the fake returns `Result.failure` for one host; the command fails and the reloaded state's `runningKits` has no `cassandra`. Control: add the entry before the node loop.

AWS adapter (target-aws `AwsClusterDatastoresTest`):
- `cassandraDelegatesToBuiltInRule` (running and not running). Control: return Cql whenever db hosts exist.
- `noDomainNamesOpensearchFlag`. Control: drop the remedy.
- `nullEndpointNamesStateAndOpensearchStatus`. Control: remove `opensearch status` from the remedy.
- `endpointGivesHttps443SigV4Region`. Control: emit `http`.

### Boundary

- The `KitName.kt` move is held by the existing `PackageBoundaryTest` "top-level packages have no cycles" rule. Control: leave `requireKitName` in `commands/` and import it from `services/KitRef.kt`; the cycle rule fails naming `commands` and `services`.
- No new SDK test. `ClusterDatastores.kt` lives in target-api, whose classpath holds no AWS SDK, so an SDK import there does not compile. `SdkBoundaryTest` in target-aws already checks target-api's main classes with no allowlist. A source-text scan of the file would be the banned kind of check.

### Integration tier

No new IT. The behaviour is resolution and argument building, covered above.

### Real cluster

Exercised by the temporal-kit change (`--target cassandra`, `--visibility opensearch`), including `cassandra stop` followed by `temporal start`, which must fail with the start remedy.
