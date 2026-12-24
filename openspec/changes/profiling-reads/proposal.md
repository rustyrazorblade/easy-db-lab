## Why

Issue #1380 (profiling top), part of epic #1045 (profiling command group for fast profile reads).  `profiling top`, `tree` and `diff` read the same thing: the merged call tree for a filter and a window, with one profiler read for each process, so no time is counted twice and no host or minute is dropped.  This change builds that read once, as a service, so the three commands only print it.  It builds on `profiling-senders` (the labels) and `profiling-services` (the port, the adapter and `BackendCall`), and ships in the `profiling-top` PR.

## What Changes

- The profiler rule, per (service, host) (owner decision): read `asprof` for a pair only when its data covers the whole window, within one step; otherwise read `ebpf`, and say why (`db0: asprof covers 10m of 60m; ebpf used`).  `--profiler ebpf|asprof` overrides.
- A presence read (`SelectSeries`, one per type ID of the kind) that gives the rule its pairs and their coverage, and prunes the tree reads to the type IDs that exist.
- Read sources built from the choices, with complement selectors, so their size does not grow with the cluster.
- `ProfileReader`, one Koin service that runs the read sequence: presence, the rule, one tree read per source, the merge, one deadline per command.
- `ProfileQueryService.presence` and `mergedTree`, a project-owned `CallTree`, the flame graph decoder and `CallTrees.merge`.
- The generic depth-first walk (`SpanTreeWalk`) moves out of `services/tracing/` to `services/trees/TreeWalk`.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `observability`: the profiler rule of the profile reads.

## Impact

- `target-api`: `services/ProfileQueryService.kt` (`presence`, `mergedTree`, `ProfilePresence`, `ProfileSource`, `ProfileTreeRequest`, `CallTree`, `CallNode`).
- Root: `services/profilereads/` (`ProfilerSelection`, `ProfilerChoice`, `ProfileReader`, `CallTrees`), `services/profilereads/pyroscope/FlameGraphDecoder.kt`, `services/trees/TreeWalk.kt` (moved), `ServicesModule`, `Constants.ProfilingQuery`.
- No new dependency, no AWS type, no event, no configuration change.
