## 1. The trace read

- [ ] 1.1 (judgement) Push a 3-service trace into Tempo 3.0.3 in a throwaway integration test and record `/api/v2/traces/<id>` as `src/test/resources/.../tempo/trace-response.json`.  Confirm the ID encoding and the response wrapper before writing the parser
- [ ] 1.2 (mechanical) `TraceQueryService.trace`, `TraceDetail`, `SpanRecord` in `target-api` (G1)
- [ ] 1.3 (mechanical) `services/tempo/TempoTraceResponse.kt` and `TempoTraceQueryService.trace` with `TempoTraceResponseTest`
- [ ] 1.4 (mechanical) Extend `TempoTraceQueryServiceIntegrationTest`

## 2. The tree

- [ ] 2.1 (judgement) `services/tracing/SpanTreeBuilder.kt` with `SpanTreeBuilderTest` (G2)
- [ ] 2.2 (judgement) `SpanTreeFolder.kt` with `SpanTreeFolderTest` (G3)
- [ ] 2.3 (judgement) `CriticalPath.kt` and `TreeTrim.kt` with their tests (G4)

## 3. The command

- [ ] 3.1 (mechanical) `commands/tracing/TreeRender.kt` with `TreeRenderTest` (G5)
- [ ] 3.2 (mechanical) `commands/tracing/json/GetJson.kt` and its golden file (G6)
- [ ] 3.3 (mechanical) `TracingGet` (positional `<trace-id>`, the trim options, `--max-lines`, `TimeWindowOptions`) registered under `Tracing`, with `TracingGetTest`

## 4. Help and docs

- [ ] 4.1 (mechanical) "See why one trace was slow" in `help/tracing.md`
- [ ] 4.2 (mechanical) `tracing get` and the `tracing.get.v1` schema in `docs/reference/commands.md`; a paragraph in `docs/user-guide/monitoring.md`

## 5. Proof

- [ ] 5.1 (mechanical) `./gradlew ktlintFormat check` on an EC2 build server
- [ ] 5.2 (judgement) The real-cluster check in the design's test plan; put the commands and output in the PR
