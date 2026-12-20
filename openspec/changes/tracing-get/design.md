## Context

This change builds on `tracing-search` (see its design): the `tracing` group, `TimeWindowOptions`, the output rules (D5: `println`, no events, versioned `--json`, non-zero exit on a backend failure, redirect refusal, `DurationText`), and the Tempo adapter on `ObservabilityHttp`.  Only what is new is here.

## Decisions

**G1. The port reads one trace.**  `TraceQueryService.trace(traceId: String, window: TimeWindow): Result<TraceLookup>`: `Found(detail)`, `OutsideWindow` when Tempo holds the trace but no span of it overlaps the window, or `NotFound`.  The port takes the ID in canonical form, 32 lowercase hex digits; the Tempo adapter refuses any other ID with a failed result before it builds the URL path.  `TraceDetail(traceId, spans: List<SpanRecord>)`.  `SpanRecord(spanId, parentSpanId?, service, operation, start: Instant, end: Instant, error: Boolean, host?, attributes: Map<String, String>)`; `attributes` are the span's own attributes, values as text.  The Tempo adapter calls `GET /api/v2/traces/<id>?start=&end=` and maps OTLP JSON in `services/tracing/tempo/TempoTraceResponse`: IDs arrive in base64 of the raw bytes (leading zeros kept) and leave as lowercase hex, `service.name`, `host.name` and `cluster` come from the resource, a status of `STATUS_CODE_ERROR` (or the number 2) is an error, a missing or empty parent ID is null.  Tempo 3.0.3 answers an unknown ID with a 200 and `{"trace":{}}`; that and a 404 are `NotFound`; any other non-200 fails, naming the request path.  Task 1.1 showed that `start`/`end` limit which stored blocks Tempo reads (the cost, #1364) but do not exclude a trace still in the live store, so the adapter returns `OutsideWindow` when no span of the trace overlaps the window.  The command checks the ID first: 1 to 32 hex digits, any case, padded on the left to 32; anything else is a usage error.  The short form stays because `/api/search` strips leading zeros (ADV-1, confirmed by `tracing-search` task 2.1), so an ID copied from a raw Tempo search is short.  The call passes `Constants.Tracing.SEARCH_TIMEOUT`.

- The window.  The shared window bounds the lookup (default the last hour).  `tracing search` and `tracing aggregate` print a ready `tracing get <id> --start <t−5m> --end <t+5m>` command, and their JSON carries each trace's time, so an agent never has to guess the window.  Not found exits non-zero with `trace <id> not found between <start> and <end>; widen the window with --since or --start`; outside the window exits non-zero with `trace <id> exists but has no span between <start> and <end>; widen the window with --since or --start`.  A window that starts in the current second or later is refused before any lookup, naming `--start` and `--end`.  Every option is checked before the lookup.  *Alternative:* look up by ID with no window.  Rejected: Tempo compaction is off, so an unbounded lookup checks every block the tenant ever wrote, and that cost grows with every run.
- Grafana (#1364).  Every trace-by-ID lookup carries a window, Grafana's too: each Tempo datasource sets `jsonData.traceQuery` (`timeShiftEnabled: true`, `spanStartTimeShift` and `spanEndTimeShift` `1h`, `Constants.Grafana.TRACE_QUERY_TIME_SHIFT`), so the trace view sends the panel's range widened by an hour each way.  Without a window a lookup reads every block of the tenant (about 10 s each, one after another, on a 30,000-block tenant).
- The scope.  The lookup is by ID across the tenant, as `--query` is.  When the trace's `resource.cluster` is not this cluster, the header says `(from cluster <c>)`.
- A partial trace.  Tempo answers `status: PARTIAL` with a message when it could not combine the whole trace.  The header prints the message, and JSON sets `partial: true`.

**G2. The tree.**  `services/tracing/SpanTreeBuilder` (pure) builds `SpanNode`s:

- Children hang under their parent, ordered by start.  A span whose parent is not in the trace is a root, marked `(parent not in trace)`.  Several roots print in start order.
- A duplicate span ID keeps the first.  A parent chain that loops is cut at the repeat, so a bad trace cannot hang the command.
- One iterative walk on `SpanNode` (`SpanTreeWalk`, an explicit stack with pre-order and post-order visits) serves the builder, the folder, every trim, the critical path and the renderer, never recursion, so a 10,000-deep chain cannot overflow the thread stack (TD14).
- Self time is the span's duration less the union of its children's intervals, clipped to the span.  The union, not the sum, so parallel children are not counted twice.

**G3. Fold.**  `SpanTreeFolder` (pure): among siblings, two or more with the same service and operation become one `GroupNode` with the count, p50 (nearest rank) and max of their durations, the sum of their self times, the error count and the hosts.  Siblings are grouped with a map keyed by (service, operation, parent-missing), so an orphan root never folds with a true root of the same service and operation, and a 100,000-span fan-out folds in linear time.  Its children are the members' children merged, then folded again by the same rule, so a fan-out of 240 reads with 2 children each prints 3 lines.  Groups and spans keep the order of their first start.  `--no-collapse` skips this step.

**G4. Trim, in this order.**

1. `--critical-path`: the backward walk Jaeger uses.  Start at the root that ends last.  From the parent's end, take the child that ends last; then take the child that ends last before that child's start, and repeat back to the parent's start (a tie goes to the longer child).  A child that ends at or before the parent's start (clock skew) is outside the parent and never taken, as in Jaeger.  Each child taken is then walked the same way, through `SpanTreeWalk`.  Each parent's children are sorted by end once, and the walk moves back through that list in one pass, so a parent with k children costs O(k log k), not O(k²) (PERF-12).  A slow call followed by a fast retry therefore shows both.  The fold does not apply, so each step of the path is its own line.
2. Fold (G3).
3. `--min-duration D`: hide a node whose duration (a group's max) is under D, with its subtree; count the hidden spans.
4. `--depth N`: cut below depth N (the roots are depth 1); count the cut spans.
5. Render, then the line cap: `--max-lines` (default 200, 0 = no cap).

The footer names each cut and the option that shows more, for example `hid 812 spans under 1ms (--min-duration)`, `cut 40 spans below depth 3 (--depth)`, `printed 200 of 512 lines (--max-lines 0 prints all)`.

**G5. Text output.**  A header: `trace <id>  start <HH:mm:ss>  duration 1.24s  spans 512  services 3`, then the partial or other-cluster note when there is one.  Then one line a node, indented two spaces a level:
`cassandra-easy-stress execute  12.3ms  self 0.4ms  app0` for a span (an `!` at the end for an error) and
`×240 cassandra-easy-stress read  p50 1.2ms  max 9ms  self 310ms  app0  !3` for a group.  `--attributes` adds each span's attributes as indented `key=value` lines under it, sorted by key.  A group has no attributes of its own; its line says `(fold off: --no-collapse)` when `--attributes` is set.

**G6. JSON.**  `tracing.get.v1`: `traceId`, `window`, `partial`, `cluster`, `start`, `durationMs`, `spanCount`, `serviceCount`, `hidden` (`belowMinDuration`, `belowDepth`), and `roots`, a list of nodes.  A node has `type` (`span` or `group`), `service`, `operation`, `startOffsetMs`, `durationMs` (span) or `count`, `p50Ms`, `maxMs` (group), `selfMs`, `hosts`, `errorCount`, `spanId` (span, else null), `parentMissing`, `attributes` (with `--attributes`, else null) and `children`.  JSON keeps the fold, `--min-duration`, `--depth` and `--critical-path`, but not the line cap.

*Alternative:* print Tempo's OTLP behind `--raw`.  Rejected: the epic forbids raw OTLP output.

## Risks / Trade-offs

- Tempo keeps traces of any size (`max_bytes_per_trace: 0`).  A trace of 100,000 spans is tens of MB of JSON, read into one string and parsed in memory; that fits the CLI's default heap.  `ObservabilityHttp`'s timeout is a read timeout between bytes, not a total, so a large trace streams for as long as bytes arrive.  This is accepted.
- A trace can still be gaining spans (Tempo cuts blocks every minute).  The tree shows what Tempo has; orphan roots show the gaps.

## Test plan

Gradle tiers run on the EC2 build servers, never on the laptop; CI runs both.  Each control is done once by the builder: break the named code, see the test fail, revert.

| Test | Tier | Control |
|---|---|---|
| `SpanTreeBuilderTest`: orphan becomes a marked root; several roots in start order; self time with overlapping children uses the union; a child past its parent is clipped; a duplicate ID kept once; a loop is cut | unit | sum the child durations |
| `LargeTreeTest`: 100,000 spans in one fan-out and a 10,000-deep chain both build, fold, trim, render and run `--critical-path` | unit | a recursive walk (it overflows on the chain) |
| `SpanTreeFolderTest`: 240 siblings fold to one line with p50 and max; their children merge and fold again (3 lines); a single span is not folded; error count and hosts summed | unit | do not refold the merged children |
| `CriticalPathTest`: a sequential slow call A then a fast retry B gives both; parallel children give the last-ending one; a tie goes to the longer span; the root that ends last | unit | keep only the last-ending child |
| `TreeTrimTest`: `--min-duration` hides subtrees and counts them; `--depth 2` counts the cut spans; trims run in G4's order | unit | apply min-duration before the fold |
| `TreeRenderTest`: header totals; span and group lines; a 512-line tree cut at 200 with the `--max-lines` footer; `--max-lines 0` prints all | unit | drop the cut footer |
| `TempoTraceResponseTest` (the fixture saved from the task 1.1 probe of Tempo 3.0.3): base64 IDs to hex; service, host and cluster from the resource; status 2 is an error; empty parent is null; `status: PARTIAL` sets partial with its message | unit | skip the base64 decode |
| `TracingGetTest` (fake `TraceQueryService`): bad ID is a usage error; a 16-digit and a 31-digit ID are padded; not found exits non-zero naming the window; another cluster's trace prints the note; a partial trace prints the message; JSON equals a golden file; redirect refused | unit | accept any ID; remove the padding |
| `TempoTraceQueryServiceIntegrationTest`, extended (spans from `OtlpSpans`): a 3-service trace comes back with every span and its parent links, decoded by the production parser (the unit fixture `trace-response.json` was saved from the task 1.1 probe, not by this test); an unknown ID is null; a window before the trace gives null, for a trace still in the ingester and for one in a block | integration | skip the base64 decode (send no `start`/`end` is controlled by `TempoTraceQueryServiceTest`, which asserts the request carries them: Tempo ignores the window for a live trace, so the integration test cannot see it) |

## QA for this change (on its PR)

The fixtures F1, F2 and F4 and the common cost rows of `tracing-search`'s QA.

- Take the slowest trace from `tracing search -s cassandra-easy-stress --sort duration -n 1` (or `--min-duration 100ms -n 1` if `tracing-span-metrics` has not merged), run the footer's `tracing get` command, then `--critical-path`, `--attributes` and `--json | jq`.  A neo4j trace prints too.
- On the synthetic trace (F4):  `--depth 2` prints the depth footer; the default prints the root, the `×240` line and the `×480` leaf line for the fan-out (3 lines); `--no-collapse --max-lines 0` prints every span; `--no-collapse --max-lines 50` prints the cut footer (the folded tree is 6 lines, under any cap); `--critical-path` prints both members of the sequential pair (the 300 ms call and the 20 ms retry) and ends at the last-ending leaf (T19).
- Pass when, for both traces, the header's span count equals Grafana's trace view for that ID.  Record wall time and response bytes in the cost table, with a row for the synthetic trace with `--no-collapse --max-lines 0` (PERF-16).  Put the commands and output in the PR.
