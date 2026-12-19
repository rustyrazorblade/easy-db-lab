## Context

This change builds on `tracing-search` (see its design): the `tracing` group, `TimeWindowOptions`, the output rules (D5: `println`, no events, versioned `--json`, non-zero exit on a backend failure, redirect refusal, `DurationText`), and the Tempo adapter on `ObservabilityHttp`.  Only what is new is here.

## Decisions

**G1. The port reads one trace.**  `TraceQueryService.trace(traceId: String, window: TimeWindow): Result<TraceDetail?>`, null when Tempo has no such trace in the window.  `TraceDetail(traceId, spans: List<SpanRecord>)`.  `SpanRecord(spanId, parentSpanId?, service, operation, start: Instant, end: Instant, error: Boolean, host?, attributes: Map<String, String>)`; `attributes` are the span's own attributes, values as text.  The Tempo adapter calls `GET /api/v2/traces/<id>?start=&end=` and maps OTLP JSON in `services/tempo/TempoTraceResponse`: IDs arrive in base64 and leave as lowercase hex, `service.name` and `host.name` come from the resource, status code 2 is an error, an empty parent ID is null.  A 404 is null; any other non-200 fails.  The command checks the ID first: 32 hex digits, or 16 (padded to 32), any case; anything else is a usage error.  The shared window bounds the lookup (default the last hour), so an ID from a wider search needs the same `--since`.  Not found exits non-zero with `trace <id> not found between <start> and <end>; widen the window with --since or --start`.

**G2. The tree.**  `services/tracing/SpanTreeBuilder` (pure) builds `SpanNode`s:

- Children hang under their parent, ordered by start.  A span whose parent is not in the trace is a root, marked `(parent not in trace)`.  Several roots print in start order.
- A duplicate span ID keeps the first.  A parent chain that loops is cut at the repeat, so a bad trace cannot hang the command.
- Self time is the span's duration less the union of its children's intervals, clipped to the span.  The union, not the sum, so parallel children are not counted twice.

**G3. Fold.**  `SpanTreeFolder` (pure): among siblings, two or more with the same service and operation become one `GroupNode` with the count, p50 (nearest rank) and max of their durations, the sum of their self times, the error count and the hosts.  Its children are the members' children merged, then folded again by the same rule, so a fan-out of 240 reads with 2 children each prints 3 lines.  Groups and spans keep the order of their first start.  `--no-collapse` skips this step.

**G4. Trim, in this order.**

1. `--critical-path`: keep the chain from the root that ends last; at each level keep the child that ends last (a tie goes to the longer one).  This is the chain that sets the end of the trace.  The fold does not apply, since each level has one span.
2. Fold (G3).
3. `--min-duration D`: hide a node whose duration (a group's max) is under D, with its subtree; count the hidden spans.
4. `--depth N`: cut below depth N (the roots are depth 1); count the cut spans.
5. Render, then the line cap: `--max-lines` (default 200, 0 = no cap).

The footer names each cut and the option that shows more, for example `hid 812 spans under 1ms (--min-duration)`, `cut 40 spans below depth 3 (--depth)`, `printed 200 of 512 lines (--max-lines 0 prints all)`.

**G5. Text output.**  A header: `trace <id>  start <HH:mm:ss>  duration 1.24s  spans 512  services 3`.  Then one line a node, indented two spaces a level:
`cassandra-easy-stress execute  12.3ms  self 0.4ms  app0` for a span (an `!` at the end for an error) and
`×240 cassandra-easy-stress read  p50 1.2ms  max 9ms  self 310ms  app0  !3` for a group.  `--attributes` adds each span's attributes as indented `key=value` lines under it, sorted by key.  A group has no attributes of its own; its line says `(fold off: --no-collapse)` when `--attributes` is set.

**G6. JSON.**  `tracing.get.v1`: `traceId`, `window`, `start`, `durationMs`, `spanCount`, `serviceCount`, `hidden` (`belowMinDuration`, `belowDepth`), and `roots`, a list of nodes.  A node has `type` (`span` or `group`), `service`, `operation`, `startOffsetMs`, `durationMs` (span) or `count`, `p50Ms`, `maxMs` (group), `selfMs`, `hosts`, `errorCount`, `spanId` (span, else null), `parentMissing`, `attributes` (with `--attributes`, else null) and `children`.  JSON keeps the fold, `--min-duration`, `--depth` and `--critical-path`, but not the line cap.

*Alternative:* print Tempo's OTLP behind `--raw`.  Rejected: the epic forbids raw OTLP output.

## Risks / Trade-offs

- Tempo keeps traces of any size (`max_bytes_per_trace: 0`).  A trace of 100,000 spans is tens of MB of JSON, parsed in memory under the 30 s request timeout.  Stress traces have a handful of spans each; a larger trace is still readable, only slower.
- A trace can still be gaining spans (Tempo cuts blocks every minute).  The tree shows what Tempo has; orphan roots show the gaps.

## Test plan

Gradle tiers run on the EC2 build servers, never on the laptop; CI runs both.  Each control is done once by the builder: break the named code, see the test fail, revert.

| Test | Tier | Control |
|---|---|---|
| `SpanTreeBuilderTest`: orphan becomes a marked root; several roots in start order; self time with overlapping children uses the union; a child past its parent is clipped; a duplicate ID kept once; a loop is cut | unit | sum the child durations |
| `SpanTreeFolderTest`: 240 siblings fold to one line with p50 and max; their children merge and fold again (3 lines); a single span is not folded; error count and hosts summed | unit | do not refold the merged children |
| `CriticalPathTest`: keeps the last-ending child at each level; a tie goes to the longer span; the root that ends last | unit | pick the longest child instead |
| `TreeTrimTest`: `--min-duration` hides subtrees and counts them; `--depth 2` counts the cut spans; trims run in G4's order | unit | apply depth before the fold |
| `TreeRenderTest`: header totals; span and group lines; a 512-line tree cut at 200 with the `--max-lines` footer; `--max-lines 0` prints all | unit | drop the cut footer |
| `TempoTraceResponseTest` (fixture recorded from Tempo 3.0.3): base64 IDs to hex; service and host from the resource; status 2 is an error; empty parent is null | unit | skip the base64 decode |
| `TracingGetTest` (fake `TraceQueryService`): bad ID is a usage error; a 16-digit ID is padded; not found exits non-zero naming the window; JSON equals a golden file; redirect refused | unit | accept any ID |
| `TempoTraceQueryServiceIntegrationTest`, extended: a 3-service trace pushed over OTLP comes back with every span and its parent links; an unknown ID is null; a window before the trace gives null | integration | skip the base64 decode |

Real cluster (in the shared QA run of `tracing-search`): take the slowest trace from `tracing search -s cassandra-easy-stress --sort duration -n 1`, then run `tracing get <id>`, `--critical-path`, `--no-collapse --max-lines 0`, `--attributes` and `--json | jq`.  Pass when the span count in the header equals the count in Grafana's trace view for that ID, the default output fits in 200 lines, and a neo4j trace prints too.  Put the commands and output in the PR.
