## Why

Issue #1380 (profiling top), part of epic #1045 (profiling command group for fast profile reads).  An agent that wants the hot code of a service or host reads a flame graph by hand today.  `profiling top` prints the top functions, with their self and total shares, in one short call.  It builds on #1379 (profiling services, plus the shared profiling base); #1381 (profiling tree) and #1382 (profiling diff) build on the call tree, the filters and the self shares that this change adds.

## What Changes

- `profiling top`: one row per function, with `SELF%`, `TOTAL%`, `SELF` (the type's unit, short form) and the full `FUNCTION` name.  A header gives the window, the filters, the total and any share Pyroscope truncated.  `--sort self|total` (default `self`), `--limit` (default 20), `--json` (`profiling.top.v1`, raw numbers).
- The shared filter options, as one picocli mixin for `top`, `tree` and `diff`: `--service`, `--host`, `--type` (default `cpu`), `--label k=v` (repeatable) and `--query`.
- `ProfileQueryService.mergedTree`: the merged call tree for one kind over a window, as a project-owned `CallTree`.  The Pyroscope adapter reads `SelectMergeStacktraces` for each type ID of the kind and merges the trees.
- `FunctionShares`: the pure self and total share of each function, which `diff` reuses.
- The generic depth-first walk (`SpanTreeWalk`) moves out of `services/tracing/` to `services/trees/TreeWalk`, so the call tree uses the same walk.
- Help recipes "find the hot code of a service or a host"; docs for the command and its schema.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `observability`: the shared profile filters and `profiling top`.

## Impact

- `target-api`: `services/ProfileQueryService.kt` (`mergedTree`, `ProfileTreeRequest`, `CallTree`, `CallNode`).
- Root: `commands/profiling/ProfilingTop.kt`, `ProfileFilterOptions.kt`, `ValueText.kt`, `json/TopJson.kt`; `services/profiling/FunctionShares.kt`; `services/profiling/pyroscope/FlameGraphDecoder.kt`; `services/trees/TreeWalk.kt` (moved); `Constants.ProfilingQuery`.
- No new dependency, no AWS type, no event, no configuration change.
