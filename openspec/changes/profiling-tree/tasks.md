## 1. The fold and the focus

- [ ] 1.1 (mechanical) `services/profiling/FoldedLine.kt` (R1)
- [ ] 1.2 (judgement) `services/profiling/CallTreeFolder.kt` on `TreeWalk` (R1), with `CallTreeFolderTest` (cutoff, chains, depth)
- [ ] 1.3 (judgement) `services/profiling/CallTreeFocus.kt` (R3), with `CallTreeFocusTest`

## 2. Commands

- [ ] 2.1 (mechanical) `commands/profiling/TreeReport.kt` (R2), reusing `top`'s header, with `TreeReportTest`
- [ ] 2.2 (mechanical) `ProfilingTree` (R4); register under `Profiling`; `Constants.ProfilingQuery.TREE_LINES = 60`, `MIN_PERCENT = 1.0`, `FOCUS_MATCHES_SHOWN = 50`, `TREE_JSON_SCHEMA`
- [ ] 2.3 (mechanical) `commands/profiling/json/TreeJson.kt` (R5) and its golden files
- [ ] 2.4 (mechanical) `ProfilingTreeTest` with a fake `ProfileQueryService`
- [ ] 2.5 (mechanical) The tree case in `PyroscopeProfileQueryServiceIntegrationTest`

## 3. Help and docs

- [ ] 3.1 (mechanical) `help/profiling.md`: "see how the hot code is reached" (`tree`, then `tree --focus` with a name from `top`)
- [ ] 3.2 (mechanical) `docs/user-guide/profiling.md` and `docs/reference/commands.md`: `profiling tree` and `profiling.tree.v1`

## 4. Proof

- [ ] 4.1 (mechanical) `./gradlew ktlintFormat check` on an EC2 build server
- [ ] 4.2 (judgement) This change's real-cluster QA on its PR (fixtures P1 and P2); put the commands, output, line counts and cost rows in the PR
