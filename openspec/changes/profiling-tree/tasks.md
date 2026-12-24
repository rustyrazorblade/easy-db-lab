## 1. The fold and the focus

- [ ] 1.1 (mechanical) `services/profilereads/FoldedLine.kt` (R1)
- [ ] 1.2 (judgement) `services/profilereads/CallTreeFolder.kt` on `TreeWalk` (R1), with `CallTreeFolderTest` (cutoff, chains, depth)
- [ ] 1.3 (judgement) `services/profilereads/CallTreeFocus.kt` (R3), with `CallTreeFocusTest`

## 2. Shared writers, moved from tracing

- [ ] 2.1 (mechanical) Move `TreeRender`'s capped line collector to `commands/readout/CappedLines` with `CappedLinesTest`; `TreeRender` uses it
- [ ] 2.2 (judgement) Move `GetJson`'s walk-and-append writer to `commands/readout/JsonTreeWriter` with `JsonTreeWriterTest`; `tracing get`'s golden files stay unchanged

## 3. Commands

- [ ] 3.1 (mechanical) `commands/profiling/TreeReport.kt` (R2), reusing `top`'s header and `CappedLines`, with `TreeReportTest`
- [ ] 3.2 (mechanical) `ProfilingTree` (R4) on `ProfileReader`; register under `Profiling`; `Constants.ProfilingQuery.TREE_LINES = 60`, `TREE_LINES_MAX = 5000`, `MIN_PERCENT = 1.0`, `FOCUS_MATCHES_SHOWN = 50`, `TREE_JSON_SCHEMA`
- [ ] 3.3 (mechanical) `commands/profiling/json/TreeJson.kt` on `JsonTreeWriter` (R5) and its golden files
- [ ] 3.4 (mechanical) `ProfilingTreeTest` with a fake `ProfileReader`
- [ ] 3.5 (mechanical) The tree case in `PyroscopeProfileQueryServiceIntegrationTest`

## 4. Help and docs

- [ ] 4.1 (mechanical) `help/profiling.md`: "see how the hot code is reached" (`tree`, then `tree --focus` with a name from `top`)
- [ ] 4.2 (mechanical) `docs/user-guide/profiling.md` and `docs/reference/commands.md`: `profiling tree` and `profiling.tree.v1`

## 5. Proof

- [ ] 5.1 (mechanical) `./gradlew ktlintFormat check` on an EC2 build server
- [ ] 5.2 (judgement) This change's real-cluster QA on its PR (fixtures P1, P2 and P4); put the commands, output, line counts and cost rows in the PR
