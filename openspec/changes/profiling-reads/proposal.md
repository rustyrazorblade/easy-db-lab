## Why

Issue #1380 (profiling top), part of epic #1045 (profiling command group for fast profile reads).  `profiling top`, `tree` and `diff` read the same thing: the merged call tree for a filter and a window, with one profiler read for each process, so no time is counted twice and no host or minute is dropped.  This change builds that read once, as a service, so the three commands only print it.  It builds on `profiling-senders` (the labels) and `profiling-services` (the port, the adapter, `BackendCall` and the read boundary), and ships in the `profiling-top` PR.

## What Changes

- The profiler rule, per (service, host) (owner decision): read `asprof` for a pair only when its data covers the whole window, measured from the pair's own point spacing (any `--loop`), with an allowance for the upload lag; otherwise read `ebpf`, and say why (`db0: asprof covers 10m of 60m; ebpf used`).  `--profiler ebpf|asprof` overrides.
- The pairs, their profilers and their type IDs come from the index-only `Series` read.  A `SelectSeries` coverage read is sent only for the `asprof` pairs, with `profiler="asprof"`, so its size does not grow with the eBPF fleet.
- Read sources built from the choices, with complement selectors and exact service-by-host groups, so their size does not grow with the cluster and no pair is read twice.
- `ProfileReader`, one Koin service that runs the read sequence: series, coverage, the rule, one tree read per source, the merge, one deadline per sequence.  The deadline is `ReadDeadline`, shared with `tracing search --sort duration`.
- `ProfileQueryService.coverage` and `mergedTree`, `series` by kind, a project-owned `CallTree`, the flame graph decoder and `CallTrees.merge`.
- The generic depth-first walk (`SpanTreeWalk`) moves out of `services/tracing/` to `services/trees/TreeWalk`.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `observability`: the profiler rule of the profile reads.

## Impact

- `target-api`: `services/ProfileQueryService.kt` (`series` by kind, `coverage`, `mergedTree`, `ProfilePair`, `ProfileCoverage`, `ProfileSource`, `SourceMatcher`, `SourceField`, `ProfileTreeRequest`, `CallTree`, `CallNode`).
- Root: `services/profilereads/` (`ProfilerSelection`, `ProfilerChoice`, `CoverageNote`, `ProfileReader`, `CallTrees`), `services/profilereads/pyroscope/FlameGraphDecoder.kt`, `services/ReadDeadline.kt` (from `DurationSortSearch`), `services/trees/TreeWalk.kt` (moved), `commands/profiling/ProfilerChoiceText.kt`, `ServicesModule`, `Constants.ProfilingQuery`.
- No new dependency, no AWS type, no event, no configuration change, no read from the nodes.
