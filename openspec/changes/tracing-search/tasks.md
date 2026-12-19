## 1. The shared time window

- [ ] 1.1 (mechanical) `target-api/common/TimeWindow.kt`: `TimeWindow`, `TimeWindowParser(clock, zone)` per D4, with `TimeWindowParserTest`
- [ ] 1.2 (mechanical) `commands/TimeWindowOptions.kt`: the picocli mixin, parser errors as `ParameterException`
- [ ] 1.3 (judgement) `LokiQueryService.query(logql, window, limit)`; `DefaultLokiQueryService` sends `start`/`end` in nanoseconds; update `LogsQuery` (mixin), `SparkLogs` (parse `--since`), `EMRSparkService` (last hour) and their tests
- [ ] 1.4 (mechanical) `LokiWindowIntegrationTest`

## 2. The trace port and the Tempo adapter

- [ ] 2.1 (judgement) Start Tempo 3.0.3 in a throwaway integration test, push spans, and record the `/api/search` response as `src/test/resources/.../tempo/search-response.json`.  Confirm `serviceStats`, the `durationMs` omission and the selected attribute shape before writing the parser
- [ ] 2.2 (mechanical) `target-api/services/TraceQueryService.kt`: the port, `TraceSearchRequest`, `TraceCriteria`, `TraceSummary` (D1)
- [ ] 2.3 (judgement) `services/tempo/TraceQl.kt` with `TraceQlTest` (D2)
- [ ] 2.4 (mechanical) `services/tempo/TempoSearchResponse.kt` and `TempoTraceQueryService` with `TempoSearchResponseTest`; `Constants.Tracing` (`DEFAULT_LIMIT = 20`, `DURATION_SORT_SAMPLE = 500`, `SPANS_PER_SPANSET = 3`); Koin binding in `ServicesModule`
- [ ] 2.5 (mechanical) `TempoTraceQueryServiceIntegrationTest`

## 3. Span metrics

- [ ] 3.1 (mechanical) `MimirQueryService.query(promql, at)` with the `time` parameter; `MimirQueryServiceTest`
- [ ] 3.2 (judgement) `services/tracing/SpanMetricsReader.services(cluster, window)` (D6) with `SpanMetricsReaderTest`
- [ ] 3.3 (mechanical) `SpanMetricsServicesIntegrationTest`

## 4. Commands

- [ ] 4.1 (mechanical) `commands/tracing/Tracing.kt` group; register in `CommandLineParser` and `CommandsModule` as `Logs` is
- [ ] 4.2 (judgement) `TracingSearch`: options, the `--query` conflicts, sort, the empty-result hint, the table (D3, D5)
- [ ] 4.3 (mechanical) `TracingServices`: the table and `+N more` (D6)
- [ ] 4.4 (mechanical) `commands/tracing/json/`: `SearchJson`, `ServicesJson`, the golden files
- [ ] 4.5 (mechanical) `TracingSearchTest`, `TracingServicesTest` with fakes of `TraceQueryService` and `SpanMetricsReader`

## 5. Stress host name

- [ ] 5.1 (mechanical) `StressJobManifestBuilder`: `NODE_NAME` and `host.name=$(NODE_NAME)` (D7); regenerate the golden Jobs; extend `StressJobManifestBuilderTest`

## 6. Help, docs, specs

- [ ] 6.1 (mechanical) `help/tracing.md` with the four recipes; the link line in `help/observability.md`; update the topic-count assertion in the help topic tests
- [ ] 6.2 (mechanical) `docs/user-guide/monitoring.md` "Tracing from the CLI"; `docs/reference/commands.md` "Tracing Commands" with both JSON schemas and the `logs query` window options
- [ ] 6.3 (mechanical) Root `CLAUDE.md` read-path line and the `observability-stack` skill: name `TraceQueryService` and `SpanMetricsReader`

## 7. Proof

- [ ] 7.1 (mechanical) `./gradlew ktlintFormat check` on an EC2 build server
- [ ] 7.2 (judgement) The real-cluster QA in the design's test plan; put the commands and output in the PR
