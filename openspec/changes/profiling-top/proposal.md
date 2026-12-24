## Why

Issue #1380 (profiling top), part of epic #1045 (profiling command group for fast profile reads).  An agent that wants the hot code of a service or host reads a flame graph by hand today.  `profiling top` prints the top functions, with their self and total shares, in one short call.  It builds on `profiling-senders` and `profiling-services` (#1379, profiling services, plus the shared profiling base) and on `profiling-reads`, which ships in the same PR.  `profiling-tree` (#1381, profiling tree) and `profiling-diff` (#1382, profiling diff) build on the filters and the self shares that this change adds.

## What Changes

- `profiling top`: one row per function, with `SELF%`, `TOTAL%`, `SELF` (the type's unit, short form) and the full `FUNCTION` name.  A header gives the window, the filters, the profiler read for each (service, host) with any coverage note, the total and any share Pyroscope truncated.  `--sort self|total` (default `self`), `--limit` (default 20), `--json` (`profiling.top.v1`, raw numbers).
- The shared filter options, as one picocli mixin for `top`, `tree` and `diff`: `--service`, `--host`, `--type` (default `cpu`), `--profiler ebpf|asprof`, `--label k=v` (repeatable) and `--query`.
- `FunctionShares`: the pure self and total share of each function, which `diff` reuses.
- `ValueText`, built on the tracing `DurationText`, which moves to `commands/readout/`.
- Help recipe "find the hot code of a service or a host"; docs for the command and its schema.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `observability`: the shared profile filters and `profiling top`.

## Impact

- Root: `commands/profiling/ProfilingTop.kt`, `ProfileFilterOptions.kt`, `ValueText.kt`, `json/TopJson.kt`; `commands/readout/DurationText.kt` (moved); `services/profilereads/FunctionShares.kt`; `Constants.ProfilingQuery`.
- No port change beyond `profiling-reads`, no new dependency, no AWS type, no event, no configuration change.
