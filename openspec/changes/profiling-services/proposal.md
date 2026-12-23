## Why

Issue #1379 (profiling services, plus the shared profiling base), part of epic #1045 (profiling command group for fast profile reads).  Today an agent that needs profile data writes its own script against Pyroscope's API, or reads the Grafana flame graph by hand.  Each investigation costs many tokens.  A `profiling` command group answers in one or two short calls.  Build order: #1379 (this change) first, then #1380 (profiling top), then #1381 (profiling tree) and #1382 (profiling diff), which both build on `top`'s call tree and self shares.

## What Changes

- New top-level command group `profiling`, with `profiling services`.  The name differs from `profile` (account profiles) and `cassandra profile` (async-profiler control on the nodes).
- A provider-neutral `ProfileQueryService` port in `target-api`, beside `TraceQueryService`, and its Pyroscope adapter on `ObservabilityHttp` (the per-client SOCKS route and the tenant header).  This change gives it `series`; `profiling-top` adds `mergedTree`.
- The neutral profile model the later changes share: `ProfileKind` (`cpu`, `alloc`, `lock`, `wall`, each with its unit), the criteria (`Filter` scoped to the cluster, or the user's `Native` selector), and the Pyroscope type map from each kind to the type IDs that each sender writes.
- Sender labels: every profile gets `profiler` (`ebpf` or `async`); Alloy names a host process by its process (Cassandra as `cassandra`, not `unspecified`); the Java agent gets `hostname`; a Java-agent pod gets one service name in both profilers.  The Cassandra label change is in the db AMI, so this change needs a bake.
- The profiler selection rule the reads share: one profiler per service, `async` when the service has async data of the type, else `ebpf`; `--profiler` overrides.
- `profiling services`: one row per service, with `SERVICE`, `HOSTS`, `PROFILERS` and `TYPES`; `--host`, the window options, `--limit`, `--json` (`profiling.services.v1`).  An empty window exits 0 with a hint.
- The tracing output parts move to one shared package, `commands/readout/`, so tracing and profiling print through the same code: the table, the terminal-safe text, the window JSON and its encoder, the time-of-day text.  `TraceSearchException` becomes the neutral `BackendReadException`, and the failure text splits into a shared part and the tracing-only cases.
- Pyroscope configuration fixes the read path needs: `max_query_length` and `max_query_lookback` set to 0 (today a window over 24h fails and data older than 7 days reads as empty), and the read timeouts that task 1.1 finds in 2.3.1.
- New help topic `help/profiling.md`.  The `observability` topic links to it.
- Docs: "Reading profiles from the CLI" in `docs/user-guide/profiling.md`; "Profiling Commands" with the JSON schema in `docs/reference/commands.md`; `docs/reference/pyroscope-configuration.md` for the new limits.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `observability`: the profiling read path, the shared filters' cluster scope, the sender labels, the profiler rule, and `profiling services`.
- `cli-help-topics`: a twelfth seed topic, `profiling`.

## Impact

- `target-api`: `services/ProfileQueryService.kt` (port, `ProfileKind`, `ProfileCriteria`, `ProfileSeries`); `services/BackendReadException.kt` (renamed from `TraceSearchException`).
- Root: `commands/profiling/`, `commands/readout/` (moved from `commands/tracing/`), `services/profiling/pyroscope/`, `CommandLineParser`, `CommandsModule`, `ServicesModule`, `Constants.ProfilingQuery`.
- Configuration: `configuration/pyroscope/config.yaml`, `config.alloy`, the new `process-names.alloy`, `PyroscopeManifestBuilder`.
- Senders: `configuration/edl-kit-lib.sh` (`edl_patch_pyroscope`), `packer/cassandra/bin/edl-profiling-reconcile` (AMI bake).
- Root: `services/profiling/ProfilerSelection.kt`.
- No new dependency, no AWS type, no event, no retention or deletion of stored data.
