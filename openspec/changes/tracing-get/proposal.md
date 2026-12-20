## Why

Issue #1355 (tracing get: show one trace as a folded span tree), part of epic #1353 (tracing command group for fast trace reads).  After `tracing search` finds a slow trace, an agent needs to see where the time went.  Tempo's raw trace is OTLP JSON: hundreds of spans, IDs in base64 and kilobytes of attributes.  A folded span tree gives the same answer in a few dozen lines.  Merge order: #1354 (tracing search, plus the shared tracing base) first; then #1359 (tracing services, the empty-search hint and --sort duration) and #1355 (tracing get) in parallel; then #1356 (tracing aggregate), which reuses `SpanBuckets` from #1359.

## What Changes

- `tracing get <trace-id>`: an indented span tree with a header of totals (duration, span count, service count).  Each line shows the service, operation, duration, self time, host and an error mark.
- Sibling spans with the same service and operation fold into one line with a count, p50 and max.
- Trim options: `--min-duration`, `--depth`, `--attributes`, `--no-collapse`, `--critical-path`.
- A cap of 200 lines (`--max-lines`).  When the tree is cut, the output says so and names the option that shows more.
- `--json`: the tree in our own schema, `tracing.get.v1`.
- `TraceQueryService` gains `trace(traceId, window)`; the Tempo adapter reads `/api/v2/traces/<id>`.
- An ID from Tempo with its leading zeros stripped is padded back.  The header marks a partial trace and a trace of another cluster.
- A "see why one trace was slow" section in `help tracing`, and the docs for the command and its schema.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `observability`: `tracing get`.

## Impact

- `target-api`: `TraceQueryService.trace`, `TraceDetail`, `SpanRecord`.
- Root: `commands/tracing/TracingGet.kt`, `services/tracing/SpanTree*.kt`, `services/tracing/tempo/TempoTraceResponse.kt`, `help/tracing.md`, the docs.
- Builds on `tracing-search` (the group, the window, the output rules, the Tempo adapter).  No new dependency.
