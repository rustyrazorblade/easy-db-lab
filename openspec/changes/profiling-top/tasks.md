## 1. Shares and values

- [ ] 1.1 (judgement) `services/profilereads/FunctionShares.kt` on `TreeWalk` (T4) with `FunctionSharesTest`
- [ ] 1.2 (mechanical) Move `DurationText` to `commands/readout/` with its test; update the tracing imports
- [ ] 1.3 (mechanical) `commands/profiling/ValueText.kt` on `DurationText` with `ValueTextTest`

## 2. Commands

- [ ] 2.1 (mechanical) `commands/profiling/ProfileFilterOptions.kt` (T3) with `ProfileFilterOptionsTest`
- [ ] 2.2 (judgement) `ProfilingTop` and its report (T5) on `ProfileReader`; register under `Profiling`; build `ProfilingEmptyHint` (`profiling-services` S7) with `ProfilingEmptyHintTest`, as its first caller
- [ ] 2.3 (mechanical) `commands/profiling/json/TopJson.kt` and its golden file; `Constants.ProfilingQuery.TOP_ROWS = 20`, `TOP_JSON_SCHEMA`
- [ ] 2.4 (mechanical) `ProfilingTopTest` with a fake `ProfileReader`

## 3. Help and docs

- [ ] 3.1 (mechanical) `help/profiling.md`: "find the hot code of a service or a host", the filter options, `--profiler` (T7)
- [ ] 3.2 (mechanical) `docs/user-guide/profiling.md` and `docs/reference/commands.md`: `profiling top` and `profiling.top.v1`

## 4. Proof

- [ ] 4.1 (mechanical) `./gradlew ktlintFormat check` on an EC2 build server
- [ ] 4.2 (judgement) This change's real-cluster QA on its PR (fixtures P1, P2 and P4); put the commands, output and cost rows in the PR
