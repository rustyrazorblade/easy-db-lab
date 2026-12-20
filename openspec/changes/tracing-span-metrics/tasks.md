## 1. The reader

- [ ] 1.1 (mechanical) `MimirQueryService.query(promql, at: Instant? = null, timeout)`; `MimirQueryServiceTest`; `Constants.Tracing.METRICS_TIMEOUT`; bind `DefaultMimirQueryService` in `ServicesModule`
- [ ] 1.2 (mechanical) `services/PromQl.kt` (M7) with `PromQlTest`; `StreamMetric` builds its selector through it
- [ ] 1.3 (mechanical) `services/tracing/SpanBuckets.kt` with `SpanBucketsTest` (M2)
- [ ] 1.4 (judgement) `SpanMetricsReader` and `MimirSpanMetricsReader` (`services`, `buckets`, the one bucket selector, the 1m check, the timeout) with `MimirSpanMetricsReaderTest`; Koin binding
- [ ] 1.5 (judgement) M6: the collector config test; then `SpanMetricsServicesIntegrationTest` with every case and its controls, and `host.name` in the key attributes if the host case fails

## 2. Commands

- [ ] 2.1 (mechanical) `commands/tracing/TracingServices.kt` (M3) registered under `Tracing`; `commands/tracing/json/ServicesJson.kt` and its goldens; `TracingServicesTest`
- [ ] 2.2 (mechanical) The empty-search hint in `TracingSearch` (M4), with its `TracingSearchTest` cases
- [ ] 2.3 (judgement) `services/tracing/DurationFloor.kt`, `Constants.Tracing.DURATION_SORT_SAMPLE = 500` and `--sort duration` in `TracingSearch` (M5) with `DurationFloorTest`, then `DurationSortIntegrationTest`

## 3. Help and docs

- [ ] 3.1 (mechanical) The recipes "which services send spans" and "find the slowest requests" in `help/tracing.md`, every recipe line in the `easy-db-lab ...` form
- [ ] 3.2 (mechanical) `tracing services`, `--sort duration` and the `tracing.services.v1` schema in `docs/reference/commands.md`; the counting rule, its gap-at-window-start limit (also in `help tracing`) and the 1% sampling note in `docs/user-guide/monitoring.md`
- [ ] 3.3 (mechanical) Root `CLAUDE.md` read-path line and the `observability-stack` skill: name `SpanMetricsReader`, `windowCount` and the connector's expiry rule

## 4. Proof

- [ ] 4.1 (mechanical) `./gradlew ktlintFormat check` on an EC2 build server
- [ ] 4.2 (judgement) This change's real-cluster QA on its PR, before it is marked ready, with the cost rows; put the commands and output in the PR
