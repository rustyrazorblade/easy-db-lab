## Why

Issue #1354 (tracing search and tracing services, plus the shared tracing base), part of epic #1353 (tracing command group for fast trace reads).  Today an agent that needs trace data curls Tempo through the SOCKS tunnel, fetches each trace and parses raw OTLP JSON.  Each investigation costs many tokens.  A `tracing` command group gives the same answer in one or two short calls.

## What Changes

- New command group `tracing` with `tracing services` and `tracing search`.
- A shared time window for every tracing command and for `logs query`: `--since` (default `1h`), or `--start` and `--end`.  A point is an ISO-8601 time, a local time of day (today), or a relative time such as `-90m`.  `--since` cannot be used with `--start`.  `logs query` and `spark logs` gain `--start` and `--end`.  One point parser serves these and `grafana annotate --time`.
- A provider-neutral `TraceQueryService` port in `target-api`, beside `LokiQueryService`, and its Tempo adapter on `ObservabilityHttp`.
- `LokiQueryService.query` takes a resolved time window instead of a `since` string.  `spark logs` and the EMR step log lookup pass one.
- `MimirQueryService` gains an instant query at a given time.  `tracing services`, the empty-search hint and `--sort duration` read the span metrics in Mimir through a neutral `SpanMetricsReader`.
- One quoting rule for LogQL, PromQL and TraceQL label values.
- Bug fixes: `logs query` and `spark logs` exit non-zero on a Loki failure; span-metric series expire from the connector after 5 minutes; Tempo accepts search windows over 7 days and long scans; span metrics carry each host's `host_name` (if the test shows they do not).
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
- Root: `commands/tracing/`, `commands/TimeWindowOptions.kt`, `common/TimeParser.kt`, `PicoEpochMillisConverter`, `services/tracing/` (with `tempo/` and `mimir/`), `PromQl`, `StreamMetric`, `LogsQuery`, `SparkLogs`, `MimirQueryService`, `StressJobManifestBuilder` (and its golden Jobs), `CommandLineParser`, the Koin modules (`Clock`, `ZoneId`, the readers).
- Configuration: the collector's `span_metrics` connector, and `tempo.yaml` (D9).
- `target-aws`: `EMRSparkService` passes a window to Loki.
- No new dependency, no AWS type, no retention or deletion of stored data.
