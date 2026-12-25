## 1. The comparison

- [ ] 1.1 (mechanical) `services/profilereads/ShareDiff.kt` (D2), with `ShareDiffTest`

- [ ] 1.2 (judgement) `ProfilerChoice.differences` and `SideDifference` (D3a), with `ProfilerChoiceDifferencesTest`; its wording in `ProfilerChoiceText`, with a `ProfilerChoiceTextTest` case.  `ProfileReader.readPair` and its tests are in `profiling-reads`

## 2. Commands

- [ ] 2.1 (judgement) `commands/profiling/BaselineOptions.kt` (D3, D4): resolving each baseline value against the new side, and the equal-sides check, with `BaselineOptionsTest`
- [ ] 2.2 (mechanical) `commands/profiling/DiffReport.kt` (D6), reusing `top`'s header pieces, with `DiffReportTest`
- [ ] 2.3 (mechanical) `ProfilingDiff` (D5); register under `Profiling`; `Constants.ProfilingQuery.DIFF_ROWS = 20`, `DIFF_JSON_SCHEMA`
- [ ] 2.4 (mechanical) `commands/profiling/json/DiffJson.kt` (D7) and its golden file
- [ ] 2.5 (mechanical) `ProfilingDiffTest` with a fake `ProfileReader`
- [ ] 2.6 (mechanical) The diff case in `PyroscopeProfileQueryServiceIntegrationTest`

## 3. Help and docs

- [ ] 3.1 (mechanical) `help/profiling.md`: "find what got slower" (`diff --baseline-end -1d`, `diff --baseline-host db0 --host db1`)
- [ ] 3.2 (mechanical) `docs/user-guide/profiling.md` and `docs/reference/commands.md`: `profiling diff` and `profiling.diff.v1`

## 4. Proof

- [ ] 4.1 (mechanical) `./gradlew ktlintFormat check` on an EC2 build server
- [ ] 4.2 (judgement) This change's real-cluster QA on its PR (fixtures P1, P2 and P4); put the commands, output and cost rows in the PR
