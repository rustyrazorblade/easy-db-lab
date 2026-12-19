## 1. Exemplars first

- [ ] 1.1 (judgement) `ExemplarsReachMimirIntegrationTest`: the rendered collector configuration into Mimir 3.2.1; record the `query_exemplars` response as `src/test/resources/.../mimir/exemplars-response.json`.  If no exemplar arrives, find the break and fix it (A6)
- [ ] 1.2 (mechanical) `MimirQueryService.exemplars(selector, window)` and `ExemplarSeries`, with `ExemplarResponseTest`

## 2. The numbers

- [ ] 2.1 (judgement) `services/tracing/BucketHistogram.kt` with `BucketHistogramTest` (A3)
- [ ] 2.2 (mechanical) `SpanMetricsReader.aggregate` and the `--by` label map (A1, A2), with `AggregateQueryTest`
- [ ] 2.3 (mechanical) Exemplar grouping and choice (A4)
- [ ] 2.4 (mechanical) `SpanMetricsAggregateIntegrationTest`

## 3. The command

- [ ] 3.1 (mechanical) `TracingAggregate` with `--service`, `--by`, `--sort`, `--limit` and `TimeWindowOptions`, registered under `Tracing`; the table and header (A5)
- [ ] 3.2 (mechanical) `commands/tracing/json/AggregateJson.kt` and its golden file
- [ ] 3.3 (mechanical) `TracingAggregateTest` with fakes

## 4. Help and docs

- [ ] 4.1 (mechanical) "Compare the latency of operations" in `help/tracing.md`
- [ ] 4.2 (mechanical) `tracing aggregate` and the `tracing.aggregate.v1` schema in `docs/reference/commands.md`; a paragraph in `docs/user-guide/monitoring.md` on bucket percentiles and exemplars

## 5. Proof

- [ ] 5.1 (mechanical) `./gradlew ktlintFormat check` on an EC2 build server
- [ ] 5.2 (judgement) The real-cluster check in the design's test plan, with the end-to-end exemplar proof; put the commands and output in the PR
