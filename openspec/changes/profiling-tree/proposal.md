## Why

Issue #1381 (profiling tree), part of epic #1045 (profiling command group for fast profile reads).  `profiling top` names the hot functions but not how they are reached.  Java stacks are often 60 to 100 frames deep, so a raw call tree is too long to read.  `profiling tree` prints the hot call paths as a folded text tree of a few dozen lines, and `--focus` prints the callers and the callees of one function.  It builds on #1379 (profiling services, plus the shared profiling base) and #1380 (profiling top: the filters, the shared read, the call tree and the tree walk).

## What Changes

- `profiling tree`: the merged call tree as an indented text tree, each line with `TOTAL%`, `SELF%` and the full function name.
- Branches below 1% of the total fold into one `… N smaller branches (x.x%)` line; `--min-percent` changes the cutoff.
- A chain of single-child frames at the same total folds into one `… N frames …` line, followed by the last frame of the chain.
- `--focus <text>` prints two trees: the callers of the matched function up to the roots, and its callees.  A text that matches more than one function fails and lists the matches.
- `--limit` (default 60 printed lines, at most 5,000) and `--json` (`profiling.tree.v1`, the folded tree as nested nodes).
- The fold and the focus are pure functions over `CallTree`, tested at unit tier with no Pyroscope.
- Help recipe "see how the hot code is reached"; docs for the command and its schema.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `observability`: `profiling tree`.

## Impact

- Root: `commands/profiling/ProfilingTree.kt`, `TreeReport.kt`, `json/TreeJson.kt`; `services/profilereads/CallTreeFolder.kt`, `CallTreeFocus.kt`, `FoldedLine.kt`; `commands/readout/CappedLines.kt` and `JsonTreeWriter.kt` (moved from tracing); `Constants.ProfilingQuery`.
- No port change, no new dependency, no AWS type, no event, no configuration change.
