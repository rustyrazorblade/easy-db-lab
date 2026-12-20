## 1. Exemplars first

- [ ] 1.1 (judgement) `ExemplarsReachMimirIntegrationTest`: the rendered collector configuration into Mimir 3.2.1; decode the `query_exemplars` response with the production parser and save it once as `src/test/resources/.../mimir/exemplars-response.json`.  Confirm that exemplars sit on the `le` bucket series.  If no exemplar arrives, find the break and fix it (A6)
- [ ] 1.2 (mechanical) `MimirQueryService.exemplars(selector, window)` and `ExemplarSeries`, with `ExemplarResponseTest`

## 2. The numbers

- [ ] 2.1 (judgement) `quantile` and `maxBucket` on `SpanBuckets` with `SpanBucketsQuantileTest` (A3)
- [ ] 2.2 (mechanical) `SpanMetricsReader.aggregate`, its `MimirSpanMetricsReader` implementation through `PromQl`, the `le` exemplar filter through a new `PromQl.regexAlternation` (each value escaped by RE2 `QuoteMeta` rules, so `+Inf` and `1.4` are literal, with a `PromQlTest` case), the retry without it, and the `--by` label map (A1, A2), with `AggregateQueryTest`
- [ ] 2.3 (mechanical) Exemplar grouping and choice, with the exemplar's time (A4)
- [ ] 2.4 (mechanical) `SpanMetricsAggregateIntegrationTest`

## 3. The command

- [ ] 3.1 (mechanical) `TracingAggregate` with `--service`, `--by`, `--sort`, `--limit` and `TimeWindowOptions`, registered under `Tracing`; the table through `TextTable`, the header and the `TraceGetHint` footer (A4, A5)
- [ ] 3.2 (mechanical) `commands/tracing/json/AggregateJson.kt` and its golden file
- [ ] 3.3 (mechanical) `TracingAggregateTest` with fakes

## 4. Help and docs

- [ ] 4.1 (mechanical) "Compare the latency of operations" in `help/tracing.md`, every recipe line in the `easy-db-lab ...` form
- [ ] 4.2 (mechanical) `tracing aggregate` and the `tracing.aggregate.v1` schema in `docs/reference/commands.md`; a paragraph in `docs/user-guide/monitoring.md` on bucket percentiles, how they differ from the dashboard's rate panels, and why exemplars cover only recent groups at scale

## 5. Proof

- [ ] 5.1 (mechanical) `./gradlew ktlintFormat check` on an EC2 build server
- [ ] 5.2 (judgement) This change's real-cluster QA on its PR, before it is marked ready, with the end-to-end exemplar proof and F5; put the commands, output and cost rows in the PR
