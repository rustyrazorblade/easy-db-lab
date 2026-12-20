## Why

Issue #1354 (tracing search, plus the shared tracing base), part of epic #1353 (tracing command group for fast trace reads).  Today an agent that needs trace data curls Tempo through the SOCKS tunnel, fetches each trace and parses raw OTLP JSON.  Each investigation costs many tokens.  A `tracing` command group gives the same answer in one or two short calls.  Merge order: #1354 (tracing search, plus the shared tracing base) first; then #1359 (tracing services, the empty-search hint and --sort duration) and #1355 (tracing get) in parallel; then #1356 (tracing aggregate), which reuses `SpanBuckets` from #1359.

## What Changes

- New command group `tracing` with `tracing search` (`--sort recent`).  `tracing services`, the empty-search hint and `--sort duration` follow in `tracing-span-metrics`.
- A shared time window for every tracing command and for `logs query`: `--since` (default `1h`), or `--start` and `--end`.  A point is an ISO-8601 time, a local time of day (today), or a relative time such as `-90m`.  `--since` cannot be used with `--start`.  `logs query` and `spark logs` gain `--start` and `--end`.  One point parser serves these and `grafana annotate --time`.
- A provider-neutral `TraceQueryService` port in `target-api`, beside `LokiQueryService`, and its Tempo adapter on `ObservabilityHttp`.
- `LokiQueryService.query` takes a resolved time window instead of a `since` string.  `spark logs` and the EMR step log lookup pass one.
- One quoting rule for LogQL and TraceQL label values, which `PromQl` reuses later.
- Bug fixes: `logs query` and `spark logs` exit non-zero on a Loki failure; Tempo accepts search windows over 7 days and long scans.
- Compact text tables by default.  `--json` prints a versioned schema we own, never Tempo's OTLP.
- The stress job's JVM reports its node alias as `host.name`, so `--host app0` finds the stress driver's spans.  Today the OTel Java agent reports the pod name.
- New help topic `help/tracing.md` with recipes.  The `observability` topic links to it.
- Docs: a "Tracing from the CLI" section in `docs/user-guide/monitoring.md`, and a "Tracing Commands" section with the JSON schemas in `docs/reference/commands.md`.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `observability`: the tracing commands, the shared time window, and `logs query --start/--end`.
- `cli-help-topics`: an eleventh seed topic, `tracing`.

## Impact

- `target-api`: `common/TimeWindow.kt`, `services/TraceQueryService.kt`; the `LokiQueryService` signature.
- `target-api`: `configuration/QueryQuoting.kt`; `Event.Logs` and three `Event.Emr.Step*` events are deleted.
- Root: `commands/tracing/`, `commands/TimeWindowOptions.kt`, `common/TimeParser.kt`, `PicoEpochMillisConverter`, `services/tracing/tempo/`, `LogsQuery`, `SparkLogs`, `StressJobManifestBuilder` (and its golden Jobs), `CommandLineParser`, the Koin modules (`Clock`, `ZoneId`, the trace reader).
- Configuration: `tempo.yaml` (D9).
- `target-aws`: `EMRSparkService` takes a `Clock` and passes a window to Loki.
- No new dependency, no AWS type, no retention or deletion of stored data.
