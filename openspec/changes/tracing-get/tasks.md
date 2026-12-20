## 1. The trace read

- [ ] 1.1 (judgement) In `TempoTraceQueryServiceIntegrationTest`, push a 3-service trace into Tempo 3.0.3 with `OtlpSpans`, decode `/api/v2/traces/<id>` with the production parser, and save it once as `src/test/resources/.../tempo/trace-response.json`.  Confirm the ID encoding, the response wrapper, the `status`/`message` fields, and whether `start`/`end` bound live data, before writing the parser.  If `tracing-search` task 2.1 shows Tempo keeps leading zeros (ADV-1), narrow the ID check to 16 or 32 digits and drop the 31-digit scenario from the spec
- [ ] 1.2 (mechanical) `TraceQueryService.trace`, `TraceDetail`, `SpanRecord` in `target-api` (G1)
- [ ] 1.3 (mechanical) `services/tracing/tempo/TempoTraceResponse.kt` and `TempoTraceQueryService.trace` with `TempoTraceResponseTest`
- [ ] 1.4 (mechanical) Extend `TempoTraceQueryServiceIntegrationTest`

## 2. The tree

- [x] 2.1 (judgement) `services/tracing/SpanTreeBuilder.kt` with `SpanTreeBuilderTest` (G2), and `SpanTreeWalk`, the one iterative walk every step uses
- [x] 2.2 (judgement) `SpanTreeFolder.kt` with `SpanTreeFolderTest` (G3)
- [x] 2.3 (judgement) `CriticalPath.kt` (the backward walk) and `TreeTrim.kt` with their tests (G4)
- [x] 2.4 (mechanical) `LargeTreeTest`

## 3. The command

- [x] 3.1 (mechanical) `commands/tracing/TreeRender.kt` with `TreeRenderTest` (G5)
- [x] 3.2 (mechanical) `commands/tracing/json/GetJson.kt` and its golden file (G6)
- [x] 3.3 (mechanical) `TracingGet` (positional `<trace-id>`, the trim options, `--max-lines`, `TimeWindowOptions`) registered under `Tracing`, with `TracingGetTest`; the partial and other-cluster notes

## 4. Help and docs

- [x] 4.1 (mechanical) "See why one trace was slow" in `help/tracing.md`, every recipe line in the `easy-db-lab ...` form
- [x] 4.2 (mechanical) `tracing get` and the `tracing.get.v1` schema in `docs/reference/commands.md`; a paragraph in `docs/user-guide/monitoring.md`

## 5. Proof

- [ ] 5.1 (mechanical) `./gradlew ktlintFormat check` on an EC2 build server
- [ ] 5.2 (judgement) This change's real-cluster QA on its PR, before it is marked ready, with the synthetic trace (F4); put the commands, output and cost rows in the PR
