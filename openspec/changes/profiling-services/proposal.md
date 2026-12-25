## Why

Issue #1379 (profiling services, plus the shared profiling base), part of epic #1045 (profiling command group for fast profile reads).  Today an agent that needs profile data writes its own script against Pyroscope's API, or reads the Grafana flame graph by hand.  Each investigation costs many tokens.  A `profiling` command group answers in one or two short calls.  Build order: `profiling-senders` (the labels), this change, `profiling-reads` and `profiling-top` (#1380, profiling top), then `profiling-tree` (#1381, profiling tree) and `profiling-diff` (#1382, profiling diff).

## What Changes

- New top-level command group `profiling`, with `profiling services`.  The name differs from `profile` (account profiles) and `cassandra profile` (async-profiler control on the nodes).
- A provider-neutral `ProfileQueryService` port in `target-api`, beside `TraceQueryService`, and its Pyroscope adapter on `ObservabilityHttp` (the per-client SOCKS route and the tenant header).  This change gives it `series`; `profiling-reads` adds the coverage and tree reads.
- The neutral profile model the later changes share: `ProfileKind` (`cpu`, `alloc`, `lock`, `wall`, each with its unit), `Profiler` (`ebpf`, `asprof`), the criteria (`Filter` scoped to the cluster, or the user's `Native` selector), and the Pyroscope type map.
- Owner rule: the `profiling` commands read only Pyroscope's query API, never async-profiler output on the nodes (no JFR file, `cassandra profile fetch`, SSH or file copy).  An ArchUnit rule, `ProfilingReadBoundaryTest`, holds it.
- The Pyroscope selector is built on the existing PromQL matcher and selector types, not a second renderer.
- `profiling services`: one row per service, with `SERVICE`, `HOSTS`, `PROFILERS` and `TYPES`; `--host`, the window options, `--json` (`profiling.services.v1`).  It shows every row.  An empty window exits 0 with a hint.
- The tracing output parts move to one shared package, `commands/readout/`, so tracing and profiling print through the same code.  `TraceSearchException` becomes the neutral `BackendReadException`, and the failure text splits into a shared part and the tracing-only cases.
- One backend-call helper, `BackendCall`, classifies every backend read failure; Tempo, Mimir and Pyroscope use it.
- Pyroscope configuration fixes the read path needs: `max_query_length` and `max_query_lookback` set to 0 (today a window over 24h fails and data older than 7 days reads as empty), and the read timeouts that task 1.1 finds in 2.3.1.
- New help topic `help/profiling.md`.  The `observability` topic links to it.
- Docs: "Reading profiles from the CLI" in `docs/user-guide/profiling.md`; "Profiling Commands" with the JSON schema in `docs/reference/commands.md`; `docs/reference/pyroscope-configuration.md` for the new limits.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `observability`: the profiling read path, the shared filters' cluster scope, and `profiling services`.
- `cli-help-topics`: a twelfth seed topic, `profiling`.

## Impact

- `target-api`: `services/ProfileQueryService.kt` (port, `ProfileKind`, `Profiler`, `ProfileCriteria`, `ProfileSeries`); `services/BackendReadException.kt` (renamed from `TraceSearchException`).
- Root: `commands/profiling/`, `commands/readout/` (moved from `commands/tracing/`), `services/BackendCall.kt`, `services/profilereads/pyroscope/`, `services/tracing/tempo/` and `services/tracing/mimir/` (onto `BackendCall`), `CommandLineParser`, `CommandsModule`, `ServicesModule`, `Constants.ProfilingQuery`.
- Configuration: `configuration/pyroscope/config.yaml`.
- No new dependency, no AWS type, no event, no retention or deletion of stored data.
