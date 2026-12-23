## 1. Confirm the pinned Pyroscope

- [ ] 1.1 (judgement) Against a real `grafana/pyroscope:2.3.1` container, push the T-plan folded stacks and send the T2 request with `curl`; record the answer in the PR.  Confirm the level layout and the delta rule, the `other` node, int64 as strings, and the answer for a selector that matches nothing.  Save the answer as `src/test/resources/.../pyroscope/flamegraph-response.json`

## 2. Shared tree walk

- [ ] 2.1 (mechanical) Move `services/tracing/SpanTreeWalk` to `services/trees/TreeWalk` with its test; update the tracing imports (T6)

## 3. The port and the adapter

- [ ] 3.1 (mechanical) `target-api/services/ProfileQueryService.kt`: `mergedTree`, `ProfileTreeRequest`, `CallTree`, `CallNode` (T1)
- [ ] 3.2 (judgement) `services/profiling/pyroscope/FlameGraphDecoder.kt` and `services/profiling/CallTrees.merge` (T2), after 1.1, with `FlameGraphDecoderTest` and `CallTreesMergeTest`
- [ ] 3.3 (mechanical) `PyroscopeProfileQueryService.mergedTree`: one read per source and ID, the cap as a constructor parameter; `Constants.ProfilingQuery.MAX_NODES`; extend `PyroscopeProfileQueryServiceTest`
- [ ] 3.4 (mechanical) `mergedTree` cases in `PyroscopeProfileQueryServiceIntegrationTest`, the double-count case included

## 4. Shares

- [ ] 4.1 (judgement) `services/profiling/FunctionShares.kt` on `TreeWalk` (T4) with `FunctionSharesTest`

## 5. Commands

- [ ] 5.1 (mechanical) `commands/profiling/ProfileFilterOptions.kt` (T3) with `ProfileFilterOptionsTest`
- [ ] 5.2 (mechanical) `commands/profiling/ValueText.kt` with `ValueTextTest`
- [ ] 5.3 (judgement) `ProfilingTop` and its report (T5): the series read, the profiler choice, the tree read; register under `Profiling`
- [ ] 5.4 (mechanical) `commands/profiling/json/TopJson.kt` and its golden file; `Constants.ProfilingQuery.TOP_JSON_SCHEMA`
- [ ] 5.5 (mechanical) `ProfilingTopTest` with a fake `ProfileQueryService`

## 6. Help and docs

- [ ] 6.1 (mechanical) `help/profiling.md`: "find the hot code of a service or a host", the filter options, `--profiler` (T7)
- [ ] 6.2 (mechanical) `docs/user-guide/profiling.md` and `docs/reference/commands.md`: `profiling top` and `profiling.top.v1`

## 7. Proof

- [ ] 7.1 (mechanical) `./gradlew ktlintFormat check` on an EC2 build server
- [ ] 7.2 (judgement) This change's real-cluster QA on its PR (fixtures P1 and P2); put the commands, output and cost rows in the PR
