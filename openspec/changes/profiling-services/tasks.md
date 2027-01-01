## 1. Confirm the pinned Pyroscope

- [ ] 1.1 (judgement) Before any adapter code, against a real `grafana/pyroscope:2.3.1` container started with the rendered `config.yaml`: push one folded profile and send the S4 `Series` request with `curl`; record the request and the answer in the PR, including whether 64-bit fields come back as strings.  Dump `/config` and list every timeout on the query path (HTTP server read and write, query frontend, query backend).  Record the Connect error body of a bad selector and of a query-frontend timeout.  Record which S8 keys exist in 2.3.1 under `limits`

## 2. Shared output and the backend call, moved from tracing

- [x] 2.1 (mechanical) Move `TextTable`, `TerminalText`, `TimeOfDayText`, `WindowJson`, `durationMs` and the JSON encoder (renamed `readoutJson`) to `commands/readout/`; update the tracing imports; move their tests
- [x] 2.2 (judgement) Rename `TraceSearchException` to `BackendReadException` in `target-api/services/BackendReadException.kt`, the `what` words passed in, so every tracing message stays; split `BackendFailureText` out of `TracingFailureText` (S6); `BackendFailureTextTest`; no tracing assertion changes
- [x] 2.3 (judgement) `services/BackendCall.kt` (S6), one instance per adapter holding the backend, port and error reader, with `BackendCallTest`; move `TempoTraceQueryService` onto `get`/`post` and `MimirSpanMetricsReader.searchFailure` onto `classify`; their tests pass with no assertion change

## 3. The port and the Pyroscope adapter

- [x] 3.1 (mechanical) `target-api/services/ProfileQueryService.kt`: the port with `series`, `ProfileKind`, `Profiler` with `parseOption`, `ProfileCriteria`, `ProfileSeries` (S1); `ProfileKindTest`
- [x] 3.2 (mechanical) `Constants.ProfilingQuery`: `READ_TIMEOUT` 150 s (above Pyroscope's 2m15s write timeout, S8), `HOSTS_SHOWN = 5`, `SERVICES_JSON_SCHEMA = "profiling.services.v1"`
- [x] 3.3 (mechanical) `services/profilereads/pyroscope/PyroscopeTypes.kt` (S2) with `PyroscopeTypesTest`; `PyroscopeSelector.kt` on `PromSelector` (S3) with `PyroscopeSelectorTest`
- [x] 3.4 (judgement) `PyroscopeSeriesResponse` and `ConnectError` (kotlinx.serialization; the Series answer holds no int64, so no number-or-string reader; `{}` is an empty list) and `PyroscopeProfileQueryService.series` on `BackendCall` (S4), after 1.1; `PyroscopeProfileQueryServiceTest`; Koin binding in `ServicesModule`
- [x] 3.5 (mechanical) `PyroscopeProfileQueryServiceIntegrationTest`: a typed folded-profile pusher (`PyroscopeFoldedPush`) in root `src/integrationTest` (service, labels, stacks with values, explicit `from` and `until`; `push(port, tenant)`), and the Java-agent JVM fixture (`PyroscopeAgentFixture`), shared with `PyroscopeAgentReplayIntegrationTest`; the test holds the lock and allocation workload and a second agent run in `wall` mode, which asserts the ID `PyroscopeTypes.WALL`.  The pusher writes label values unquoted (`name=svc{cluster=a,hostname=db1}`, URL-encoded): `/ingest` stores a quoted value with its quotes (task 1.1)

## 4. Pyroscope configuration

- [x] 4.1 (mechanical) S8 in `configuration/pyroscope/config.yaml` (the limits, and the three timeouts S8 names), checked by the integration test's `/api/v1/status/config` assertion; `docs/reference/pyroscope-configuration.md`

## 5. Commands

- [x] 5.1 (mechanical) `commands/profiling/Profiling.kt` group; register in `CommandLineParser` and `CommandsModule` as `Tracing` is
- [x] 5.2 (mechanical) `ProfilingSourcesText` (S7); `ProfilingEmptyHint` is built by `profiling-top` (#1380) with its first caller
- [x] 5.3 (judgement) `ProfilingServices` and `ProfilingServicesReport` (S5), with `ProfilingServicesReportTest`
- [x] 5.4 (mechanical) `commands/profiling/json/ServicesJson.kt` and its golden file
- [x] 5.5 (mechanical) `ProfilingServicesTest` with a fake `ProfileQueryService`
- [x] 5.6 (judgement) `architecture/ProfilingReadBoundaryTest`, the allowlist and the denylist rules, and the control fixtures in `commands.profiling.fixtures` and `services.profilereads.fixtures`: four that break both rules, two that break only the allowlist (S10)

## 6. Help, docs, specs

- [x] 6.1 (mechanical) `help/profiling.md` (S9); the link line in `help/observability.md`; update the topic-count assertion in the help topic tests
- [x] 6.2 (mechanical) `docs/user-guide/profiling-cli.md` (reading profiles from the CLI) and `docs/user-guide/profiling-sources.md` (split out of `docs/user-guide/profiling.md`), and `docs/reference/profiling-commands.md` (the command reference with `profiling.services.v1`), each linked from the page it came from
- [x] 6.3 (mechanical) Root `CLAUDE.md` read-path line (`ProfileQueryService`, its Pyroscope adapter, `BackendCall`, and the S10 rule that the read path never reads the nodes), the `observability-stack` skill (S8)

## 7. Proof

- [ ] 7.1 (mechanical) `./gradlew ktlintFormat check` on an EC2 build server
- [ ] 7.2 (judgement) This change's real-cluster QA on its PR (fixtures P1 to P3); put the commands, output and cost rows in the PR
