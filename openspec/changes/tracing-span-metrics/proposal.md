## Why

Issue #1359 (tracing services, the empty-search hint and --sort duration), part of epic #1353 (tracing command group for fast trace reads).  `tracing services`, the empty-search hint, `--sort duration` and `tracing aggregate` all read the collector's span metrics in Mimir.  Each needs to know which series grew in a window and by how much.  Today's counter math (`increase`) reads a duration-histogram series born in the window as 0, so a one-burst service has no duration buckets.  This change gives the span-metric reads one owned counting rule and one bucket reader, and builds the span-metric parts of `tracing search` on them.  Merge order: #1354 (tracing search, plus the shared tracing base) first; then #1359 (tracing services, the empty-search hint and --sort duration) and #1355 (tracing get) in parallel; then #1356 (tracing aggregate), which reuses `SpanBuckets` from #1359.

## What Changes

- A neutral `SpanMetricsReader` with a Mimir implementation, and one counting rule that counts a series born in the window by its last value.
- One bucket reader (`SpanBuckets`) for the duration floor now and for `tracing aggregate` later.
- `tracing services`: the services and operations with spans in the window, with counts.
- `tracing search`: an empty result lists the services with spans; `--sort duration` finds the slowest traces above a floor read from the span metrics, in at most 3 searches.
- `PromQl` (root): quoted selectors, the counting rule, `sum by`, and an escaped regex alternation.
- `MimirQueryService.query(promql, at)` and the tracing timeout on every span-metric call.
- The `span_metrics` connector keeps no series expiry, and carries each host's `host_name` (if the test shows it does not today).

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `observability`: `tracing services`, the empty-search hint and `tracing search --sort duration`.

## Impact

- Root: `services/tracing/` (`SpanMetricsReader`, `SpanBuckets`, `DurationFloor`), `services/tracing/mimir/MimirSpanMetricsReader`, `services/PromQl`, `MimirQueryService`, `StreamMetric`, `commands/tracing/TracingServices.kt`, `TracingSearch`, `help/tracing.md`, the docs.
- Configuration: the collector's `span_metrics` connector.
- Builds on `tracing-search` (the group, the window, the output rules, `TracingSearch`).  No new dependency, no AWS type, no retention or deletion of stored data.
