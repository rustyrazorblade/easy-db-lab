## 1. The shared time window

- [ ] 1.1 (mechanical) `target-api/common/TimeWindow.kt` (`TimeWindow` only); root `common/TimeParser.kt` per D4, with `TimeParserTest`
- [ ] 1.2 (mechanical) `PicoEpochMillisConverter` delegates to `TimeParser.parsePoint`; extend its test
- [ ] 1.3 (mechanical) `Clock` and `ZoneId` bindings in `ServicesModule`; the fixed `Clock` and `America/Los_Angeles` in `BaseKoinTest`; `KoinModulesResolutionTest` covers them
- [ ] 1.4 (mechanical) `commands/TimeWindowOptions.kt`: the picocli mixin with a per-command default length, `resolve(clock, zone)`, parser errors as `ParameterException`
- [ ] 1.5 (judgement) `LokiQueryService.query(logql, window, limit)`; `DefaultLokiQueryService` sends `start`/`end` in nanoseconds; `LogsQuery` and `SparkLogs` use the mixin (`spark logs` default 1d); `EMRSparkService` passes the last hour; update their tests
- [ ] 1.6 (mechanical) D11: `LogsQuery` and `SparkLogs` print with `println` and throw `CommandFailedException`; delete `Event.Logs` and the three `Event.Emr.Step*` events; update `events/CLAUDE.md`
- [ ] 1.7 (mechanical) `LokiWindowIntegrationTest`

## 2. The trace port and the Tempo adapter

- [ ] 2.0 (mechanical) A typed `OtlpSpans` builder in root `src/integrationTest` (kotlinx.serialization data classes: service, operation, start, duration, parent, error, attributes, host; `push(port)`).  Move the four existing string-built callers (`CollectorReplayIntegrationTest`, `CompactorPodIntegrationTest`, `TempoBlockDurabilityIntegrationTest`, `TeardownFlushIntegrationTest`) onto it
- [ ] 2.1 (judgement) Before any code that depends on them, confirm three reviewer claims against a real `grafana/tempo:3.0.3` container and record the result in the PR: (a) ADV-1, does `/api/search` strip leading zeros from `traceID` (push a trace whose ID starts with `0`); (b) ADV-3, is `with(most_recent=true)` accepted, and does it return the newest trace where the plain query does not (old and new traces, limit 1); (c) ADV-5, is an 8-day search refused, and by which setting.  Then pick the D3/D9 branch each result selects.  In `TempoTraceQueryServiceIntegrationTest`, push spans into Tempo 3.0.3 and decode the live `/api/search` response with the production parser.  Save it once as `src/test/resources/.../tempo/search-response.json`, with a leading-zero trace ID.  Confirm before writing the parser: `serviceStats`, the `durationMs` omission, the selected attribute shape, `metrics.inspectedBytes`, `with(most_recent=true)`, the quoted `."key"` form, and whether the search honours `start`/`end` for live data.  Confirm the D9 keys in the pinned Tempo and collector
- [ ] 2.2 (mechanical) `target-api/services/TraceQueryService.kt`: the port, `TraceSearchRequest`, `TraceCriteria`, `TraceSummary`, `TraceSearchResult` (D1)
- [ ] 2.3 (mechanical) `target-api/configuration/QueryQuoting.kt`; `LogQl.quote` calls it (D10)
- [ ] 2.4 (judgement) `services/tracing/tempo/TraceQl.kt` with `TraceQlTest` (D2), after 2.1 (the `most_recent` branch)
- [ ] 2.5 (mechanical) `services/tracing/tempo/TempoSearchResponse.kt` and `TempoTraceQueryService` with `TempoSearchResponseTest` and `TempoTraceQueryServiceTest`; `Constants.Tracing` (`DEFAULT_LIMIT = 20`, `DURATION_SORT_SAMPLE = 500`, `SPANS_PER_SPANSET = 3`, `SEARCH_TIMEOUT`); Koin binding in `ServicesModule`
- [ ] 2.6 (mechanical) Finish `TempoTraceQueryServiceIntegrationTest`

## 3. Span metrics and the configuration fixes

- [ ] 3.1 (mechanical) `MimirQueryService.query(promql, at: Instant? = null)`; `MimirQueryServiceTest`; bind `DefaultMimirQueryService` in `ServicesModule`
- [ ] 3.2 (mechanical) `PromQl` beside `LogQl` with `PromQlTest`; `StreamMetric` builds its selector through it
- [ ] 3.3 (judgement) `services/tracing/SpanMetricsReader` (interface) and `services/tracing/mimir/MimirSpanMetricsReader` (`services`, `durationBuckets`) with `MimirSpanMetricsReaderTest`; Koin binding
- [ ] 3.4 (judgement) D9 configuration: `metrics_expiration`, the Tempo window limit (as 2.1 found) and write timeout, with their config tests; then the host case of `SpanMetricsServicesIntegrationTest`, and `host.name` in the key attributes if it fails
- [ ] 3.5 (mechanical) The rest of `SpanMetricsServicesIntegrationTest`

## 4. Commands

- [ ] 4.1 (mechanical) `commands/tracing/Tracing.kt` group; register in `CommandLineParser` and `CommandsModule` as `Logs` is
- [ ] 4.2 (mechanical) `commands/tracing/TextTable.kt` and `DurationText.kt`
- [ ] 4.3 (judgement) `TracingSearch`: options, the `--query` conflict list, the empty-result hint and its failure order, the `tracing get` footer (D2, D3, D5)
- [ ] 4.4 (judgement) The duration sort floor (D3) with `DurationSortTest`, then `DurationSortIntegrationTest`
- [ ] 4.5 (mechanical) `TracingServices`: the table, `+N more`, the 1m floor (D6)
- [ ] 4.6 (mechanical) `commands/tracing/json/`: `SearchJson`, `ServicesJson`, the golden files
- [ ] 4.7 (mechanical) `TracingSearchTest`, `TracingServicesTest` with fakes of `TraceQueryService` and `SpanMetricsReader`

## 5. Stress host name

- [ ] 5.1 (mechanical) `StressJobManifestBuilder`: `K8S_NODE_NAME` in the stress container through one helper, and `host.name=$(K8S_NODE_NAME)` (D7); regenerate the golden Jobs; extend `StressJobManifestBuilderTest`

## 6. Help, docs, specs

- [ ] 6.1 (mechanical) `help/tracing.md` with the four recipes, every recipe line in the `easy-db-lab ...` form; the link line in `help/observability.md`; update the topic-count assertion in the help topic tests
- [ ] 6.2 (mechanical) `docs/user-guide/monitoring.md` "Tracing from the CLI"; `docs/reference/commands.md` "Tracing Commands" with both JSON schemas and the `logs query` window options
- [ ] 6.3 (mechanical) Root `CLAUDE.md` read-path line and the `observability-stack` skill: name `TraceQueryService`, `SpanMetricsReader` and the D9 settings

## 7. Proof

- [ ] 7.1 (mechanical) `./gradlew ktlintFormat check` on an EC2 build server
- [ ] 7.2 (judgement) The real-cluster QA plan in the design, with the cost table; put the commands and output in the PR
