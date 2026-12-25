## 1. Confirm the pinned Pyroscope

- [ ] 1.1 (judgement) Against a real `grafana/pyroscope:2.3.1` container: push the test stacks and send the E1 `Series` (with the type matcher), `SelectSeries` and `SelectMergeStacktraces` requests with `curl`; record the answers in the PR.  Confirm the level layout and the delta rule, the `other` node, int64 as strings, the answer for a selector that matches nothing, that a step with no data has no point, that a point is labelled with its step's end from `start`, and the point time of a push with known `from`/`until` at a known step (a folded push and a JFR push).  Confirm that `hostname=~"db0|"` matches a set with no `hostname`.  Save the flame graph answer as `src/test/resources/.../pyroscope/flamegraph-response.json`

## 2. Shared tree walk and deadline

- [ ] 2.1 (mechanical) Move `services/tracing/SpanTreeWalk` to `services/trees/TreeWalk` with its test; `sum` over `Long`; update the tracing imports (E6)
- [ ] 2.2 (mechanical) Extract `services/ReadDeadline` from `DurationSortSearch` with `ReadDeadlineTest`; `DurationSortSearch` uses it, its tests unchanged (E4)

## 3. The port and the adapter

- [ ] 3.1 (mechanical) `target-api/services/ProfileQueryService.kt`: `series` by kind, `coverage`, `mergedTree`, `ProfilePair`, `ProfileCoverage`, `ProfileSource`, `SourceMatcher`, `SourceField`, `ProfileTreeRequest`, `CallTree`, `CallNode` (E1)
- [ ] 3.2 (judgement) `services/profilereads/pyroscope/FlameGraphDecoder.kt` and `services/profilereads/CallTrees.merge` (E5), after 1.1, with `FlameGraphDecoderTest` and `CallTreesMergeTest`
- [ ] 3.3 (mechanical) `PyroscopeProfileQueryService`: the type matcher on `series`, `coverage` and `mergedTree` on `BackendCall`; `SourceMatcher` rendering in `PyroscopeSelector`; the cap as a constructor parameter; `Constants.ProfilingQuery.MAX_NODES`; the debug log of each read; extend `PyroscopeProfileQueryServiceTest`; for the CPU kind, the coverage read and an `asprof` source carry `asprof_event!="wall"` and the other kinds do not (control: drop it, the CPU case fails)

## 4. The rule and the reader

- [ ] 4.1 (judgement) `services/profilereads/ProfilerSelection.kt`, `ProfilerChoice` and `CoverageNote` (E2, E3), with `ProfilerSelectionTest` and `ProfilerChoiceSourcesTest`; `Constants.ProfilingQuery.COVERAGE_STEPS`, and the `const val`s `COVERAGE_MIN_STEP_SECONDS`, `COVERAGE_MAX_SPACING_SECONDS` and `UPLOAD_LAG_SECONDS` (E2 shape)
- [ ] 4.2 (mechanical) `commands/profiling/ProfilerChoiceText.kt` with `ProfilerChoiceTextTest`
- [ ] 4.3 (judgement) `services/profilereads/ProfileReader.kt` (E4), `read` and `readPair`, with `ProfileReaderTest`; `Constants.ProfilingQuery.READ_DEADLINE`; Koin binding in `ServicesModule`
- [ ] 4.4 (mechanical) The tree, coverage and double-count, and label cases in `PyroscopeProfileQueryServiceIntegrationTest`

## 5. Docs

- [ ] 5.1 (mechanical) `help/profiling.md` and `docs/user-guide/profiling.md`: the profiler rule, coverage by the session's own cadence, the note and `--profiler`; root `CLAUDE.md` read-path line (`ProfileReader`, `ReadDeadline`)

## 6. Proof

- [ ] 6.1 (mechanical) `./gradlew ktlintFormat check` on an EC2 build server; the real-cluster proof is the `profiling-top` QA
