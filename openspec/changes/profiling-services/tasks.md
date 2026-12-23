## 1. Confirm the pinned Pyroscope

- [ ] 1.1 (judgement) Before any adapter code, against a real `grafana/pyroscope:2.3.1` container started with the rendered `config.yaml`: push one folded profile and send the S4 `Series` request with `curl`; record the request and the answer in the PR, including whether 64-bit fields come back as strings.  Dump `/config` and list every timeout on the query path (HTTP server read and write, query frontend, query backend).  Confirm the Connect error body of a bad selector.  Record which S8 keys exist in 2.3.1 under `limits`

## 1a. Sender labels (S0)

- [ ] 1a.1 (judgement) Confirm against a `grafana/alloy:v1.20.0` container that `import.file` loads a `declare` module and that the component API shows its exported targets; then move the naming rules to `configuration/pyroscope/process-names.alloy`, import it from `config.alloy`, ship it in the eBPF agent ConfigMap (`PyroscopeManifestBuilder`, its golden manifest), add `profiler="ebpf"`, and the pod label rule; `AlloyProcessNamesIntegrationTest`
- [ ] 1a.2 (mechanical) `edl_patch_pyroscope`: pod label, `EDL_NODE_NAME`, `hostname` and `profiler` labels; `kit-lib.test.sh`
- [ ] 1a.3 (mechanical) `edl-profiling-reconcile`: `profiler=async`; its test; label the issue `requires-ami-bake`

## 2. Shared output, moved from tracing

- [ ] 2.1 (mechanical) Move `TextTable`, `TerminalText`, `TimeOfDayText`, `WindowJson`, `durationMs` and the JSON encoder (renamed `readoutJson`) to `commands/readout/`; update the tracing imports; move their tests
- [ ] 2.2 (judgement) Rename `TraceSearchException` to `BackendReadException` in `target-api/services/BackendReadException.kt`, with neutral message words; split `BackendFailureText` out of `TracingFailureText` (S6); `BackendFailureTextTest`; tracing tests still pass unchanged apart from imports

## 3. The port and the Pyroscope adapter

- [ ] 3.1 (mechanical) `target-api/services/ProfileQueryService.kt`: the port with `series`, `ProfileKind` and `Profiler` with `parse`, `ProfileCriteria`, `ProfileSeries`, `ProfileSource` (S1); `ProfileKindTest`
- [ ] 3.1a (judgement) `services/profiling/ProfilerSelection.kt` (S10), with `ProfilerSelectionTest`; `RegexQuote`
- [ ] 3.2 (mechanical) `Constants.ProfilingQuery`: `DEFAULT_LIMIT = 20`, `READ_TIMEOUT` 130 s, `HOSTS_SHOWN = 5`, `SERVICES_JSON_SCHEMA = "profiling.services.v1"`
- [ ] 3.3 (mechanical) `services/profiling/pyroscope/PyroscopeTypes.kt` (S2) with `PyroscopeTypesTest`; `PyroscopeSelector.kt` (S3) with `PyroscopeSelectorTest`
- [ ] 3.4 (judgement) `PyroscopeSeriesResponse` and `ConnectError` (kotlinx.serialization, int64 as number or string) and `PyroscopeProfileQueryService.series` (S4), after 1.1; `PyroscopeProfileQueryServiceTest`; Koin binding in `ServicesModule`
- [ ] 3.5 (mechanical) `PyroscopeProfileQueryServiceIntegrationTest`: a typed folded-profile pusher in root `src/integrationTest` (service, labels, stacks with values; `push(port, tenant)`) and the Java-agent JVM fixture shared with `PyroscopeAgentReplayIntegrationTest`

## 4. Pyroscope configuration

- [ ] 4.1 (mechanical) S8 in `configuration/pyroscope/config.yaml` (the limits, and each timeout 1.1 listed) with its config test; `docs/reference/pyroscope-configuration.md`

## 5. Commands

- [ ] 5.1 (mechanical) `commands/profiling/Profiling.kt` group; register in `CommandLineParser` and `CommandsModule` as `Tracing` is
- [ ] 5.2 (mechanical) `ProfilingSourcesText` and `ProfilingEmptyHint` (S7)
- [ ] 5.3 (judgement) `ProfilingServices` and `ProfilingServicesReport` (S5), with `ProfilingServicesReportTest`
- [ ] 5.4 (mechanical) `commands/profiling/json/ServicesJson.kt` and its golden file
- [ ] 5.5 (mechanical) `ProfilingServicesTest` with a fake `ProfileQueryService`

## 6. Help, docs, specs

- [ ] 6.1 (mechanical) `help/profiling.md` (S9); the link line in `help/observability.md`; update the topic-count assertion in the help topic tests
- [ ] 6.2 (mechanical) `docs/user-guide/profiling.md` "Reading profiles from the CLI"; `docs/reference/commands.md` "Profiling Commands" with `profiling.services.v1`
- [ ] 6.3 (mechanical) Root `CLAUDE.md` read-path line (`ProfileQueryService`, its Pyroscope adapter), `configuration/CLAUDE.md` (the S0 labels) and the `observability-stack` skill (S0, S8)

## 7. Proof

- [ ] 7.1 (mechanical) `./gradlew ktlintFormat check` on an EC2 build server
- [ ] 7.2 (judgement) This change's real-cluster QA on its PR (fixtures P1 to P3); put the commands, output and cost rows in the PR
