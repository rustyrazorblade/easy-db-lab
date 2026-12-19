## Why

Issue #1356 (tracing aggregate: per-operation latency and errors from span metrics), part of epic #1353 (tracing command group for fast trace reads).  To compare the latency of a service's operations, an agent now writes PromQL over the span-metric histograms and reads JSON.  One command can print the per-group count, rate, errors and percentiles, with a trace ID for each group to open with `tracing get`.  Merge order: #1354 (tracing search, plus the shared tracing base) first; then #1359 (tracing services, the empty-search hint and --sort duration) and #1355 (tracing get) in parallel; then #1356 (tracing aggregate), which reuses `SpanBuckets` from #1359.

## What Changes

- `tracing aggregate --service X [--by operation|status|method|route|http-status|db-system|host] [--sort p99|rate|errors]`, plus the shared window options and `--limit`.  `--by service` is left out: `--service` is required, so it would give one row.
- The numbers come from the collector's span metrics in Mimir (`traces_spanmetrics_*`), the series the dashboards use.  The Tempo metrics generator stays off.
- Percentiles are computed from the histogram buckets on the client, and the header says so.  A percentile above the top bucket prints `>10s`.
- Each group carries its slowest exemplar's trace ID and time, and the footer prints a ready `tracing get` command.  `MimirQueryService` gains an exemplar query.  An integration test and the real cluster prove that exemplars reach Mimir; if they do not, this change fixes the path.
- `--json`: the groups in our own schema, `tracing.aggregate.v1`.
- A "compare the latency of operations" section in `help tracing`, and the docs.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `observability`: `tracing aggregate`.

## Impact

- Root: `commands/tracing/TracingAggregate.kt`, `services/tracing/SpanMetricsReader` (aggregate), `SpanBuckets` (quantiles), `MimirQueryService.exemplars`, `help/tracing.md`, the docs.
- Perhaps the collector or Mimir configuration, only if the exemplar proof fails.
- Builds on `tracing-search` (the group, the window, the output rules) and `tracing-span-metrics` (`SpanMetricsReader`, the counting rule, `SpanBuckets`, `PromQl`).  No new dependency.
