## 1. Confirm the pinned Pyroscope

- [ ] 1.1 (judgement) Against a real `grafana/pyroscope:2.3.1` container: push the test stacks and send the E1 `SelectSeries` and `SelectMergeStacktraces` requests with `curl`; record the answers in the PR.  Confirm the level layout and the delta rule, the `other` node, int64 as strings, the answer for a selector that matches nothing, that a step with no data has no point, and which time a JFR chunk uploaded with `from`/`until` gets (it sets `COVERAGE_MIN_STEP`).  Save the flame graph answer as `src/test/resources/.../pyroscope/flamegraph-response.json`

## 2. Shared tree walk

- [ ] 2.1 (mechanical) Move `services/tracing/SpanTreeWalk` to `services/trees/TreeWalk` with its test; `sum` over `Long`; update the tracing imports (E6)

## 3. The port and the adapter

- [ ] 3.1 (mechanical) `target-api/services/ProfileQueryService.kt`: `presence`, `mergedTree`, `ProfilePresence`, `ProfileSource` and its matchers, `ProfileTreeRequest`, `CallTree`, `CallNode` (E1)
- [ ] 3.2 (judgement) `services/profilereads/pyroscope/FlameGraphDecoder.kt` and `services/profilereads/CallTrees.merge` (E5), after 1.1, with `FlameGraphDecoderTest` and `CallTreesMergeTest`
- [ ] 3.3 (mechanical) `PyroscopeProfileQueryService.presence` and `mergedTree` on `BackendCall`; the cap as a constructor parameter; `Constants.ProfilingQuery.MAX_NODES`; extend `PyroscopeProfileQueryServiceTest`

## 4. The rule and the reader

- [ ] 4.1 (judgement) `services/profilereads/ProfilerSelection.kt` and `ProfilerChoice` (E2, E3), with `ProfilerSelectionTest` and `ProfilerChoiceSourcesTest`; `Constants.ProfilingQuery.COVERAGE_STEPS`, `COVERAGE_MIN_STEP`
- [ ] 4.2 (judgement) `services/profilereads/ProfileReader.kt` (E4) with `ProfileReaderTest`; `Constants.ProfilingQuery.READ_DEADLINE`; Koin binding in `ServicesModule`
- [ ] 4.3 (mechanical) The read, double-count and label cases in `PyroscopeProfileQueryServiceIntegrationTest`

## 5. Docs

- [ ] 5.1 (mechanical) `help/profiling.md` and `docs/user-guide/profiling.md`: the profiler rule, the coverage note and `--profiler`; root `CLAUDE.md` read-path line (`ProfileReader`)

## 6. Proof

- [ ] 6.1 (mechanical) `./gradlew ktlintFormat check` on an EC2 build server; the real-cluster proof is the `profiling-top` QA
