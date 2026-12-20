## Context

This change builds on `tracing-search` (the `tracing` group, `TimeWindowOptions`, the output rules D5, `TraceGetHint`) and on `tracing-span-metrics` (`SpanMetricsReader.buckets`, the counting rule `windowCount` M1, `SpanBuckets` M2, `PromQl` M7, the 1m window check and the tracing timeout, and the connector settings M6).  The `span_metrics` connector writes `traces_spanmetrics_duration_milliseconds_bucket` with buckets 2 ms to 10 s plus `+Inf`, and the labels listed in that design.  Exemplars are on in the connector, and Mimir allows 100,000 per tenant (`max_global_exemplars_per_user`).  No one has shown an exemplar arriving end to end.

## Decisions

**A1. Two Mimir calls.**  `SpanMetricsReader.aggregate(cluster, service, by, window)` returns neutral `AggregateGroup`s; `MimirSpanMetricsReader` builds both queries through `PromQl` and the one bucket selector of M2, so `--service` is escaped:

1. `buckets(BucketQuery(..., by = <label>))`: `sum by (le, status_code, <label>) (windowCount(traces_spanmetrics_duration_milliseconds_bucket{cluster="<c>", service_name="<s>", source=""}))`, an instant query at the window's end.  It has no `> 0`: a bucket that holds no span must stay, because a quantile interpolates from the bound of the bucket below it; a group with a count of 0 is dropped after the read (A3).  It gives each group's buckets and, through `status_code`, its errors.  A series born in the window counts its first flush (M1), so a one-burst group is not left out.
2. `MimirQueryService.exemplars(selector, window)`: `GET /prometheus/api/v1/query_exemplars?query=<selector>&start=&end=`.  The selector is query 1's, plus `le=~"<b1>|<b2>|..."`: the distinct bounds of each group's top 2 non-empty buckets (at most 16), as the `le` strings of query 1's response, joined by `PromQl.regexAlternation`, so `+Inf` and `1.4` match literally and a group with spans over 10 s does not make the query invalid (PERF-11).  An exemplar sits on the bucket series that holds its value, so this keeps the slowest exemplars and drops most of the 100,000-entry ring from the response.  The ring may hold no exemplar for a group's top buckets; the groups left with none are asked once more in one call without the `le` filter, whose selector adds `<label>=~regexAlternation(<those group keys>)` (a `(none)` group uses `<label>=""`), so the retry never fetches the whole ring (ADV-24, PERF-15, PERF-18).  Task 1.1 confirms that the exemplars are on the `le` series; if they are not, the filter is left out.  It returns `ExemplarSeries(labels, exemplars: [(traceId, valueMs, time)])`.  A failure of either call fails the command with the error that names Mimir; the table is not printed with a `-` column, because `-` means the ring holds no exemplar, not that Mimir failed.

The series stay in Mimir's store, so any window works.  Exemplars live only in the cluster's Mimir ingester memory (a ring of 100,000 for the tenant), so an older window, or one before a Mimir restart, can have none.  The column then prints `-`.

**A2. `--by`.**  It maps to the label: `operation`→`span_name` (default), `status`→`status_code`, `method`→`http_method`, `route`→`http_route`, `http-status`→`http_status_code`, `db-system`→`db_system`, `host`→`host_name`.  Those are the dimensions the connector writes.  `service` is not a value: `--service` is required, so it would always give one row.  An unknown value is a usage error that lists the valid ones.  A series without the label (an `http_route` on a database span) groups under `(none)`.  `--service` is required, as in the issue.

**A3. Honest percentiles.**  This change adds `quantile(q)` and `maxBucket` to `SpanBuckets` (M2), which already reads the bounds from the `le` labels, makes the counts monotonic and takes `count` from `+Inf`.  It takes one group's cumulative bucket counts, summed over status:

- `rate` is count divided by the window's seconds.  `error%` is the `STATUS_CODE_ERROR` count over the total.
- A quantile q has rank `q × count`.  In the first bucket whose cumulative count reaches the rank, the value is interpolated linearly from the bucket's lower bound (0 for the first) to its upper bound, which is Prometheus's `histogram_quantile` rule.  So for every rank below the top bucket the value equals `histogram_quantile(q, sum by (le, <label>) (<windowCount of the bucket series>))` at the window's end.  It does not equal a dashboard panel, which plots `rate` over `$__rate_interval`.  A rank that lands in `+Inf` is `AboveTop(10s)` and prints `>10s`.
- `max bucket` is the smallest bound whose cumulative count equals `count` (`≤800ms`), or `>10s`.
- A group with a count of 0 is left out.

The header says the percentiles come from histogram buckets (2ms to 10s), and that `>10s` means above the top bucket.

**A4. Exemplar per group.**  Each exemplar series is put in its group by the same label.  The group's exemplar is the one with the largest value: the slowest sampled span.  The trace ID is read from the exemplar label `trace_id` and printed as 32 lowercase hex digits, so `tracing get <id>` takes it as is.  The footer prints a ready command for the exemplar of the first shown row that has one through `TraceGetHint`, with ISO-8601 UTC times five minutes either side of the exemplar's time, because `tracing get` reads only its own window.

**A5. Sort, limit, output.**  `--sort p99` (default; `>10s` ranks highest), `rate`, or `errors` (error percentage, ties by error count), all descending.  `--limit`/`-n` defaults to 20 groups, with `+N more groups` after them.  Columns: group, count, rate/s, err%, p50, p95, p99, max bucket, exemplar.  No span metrics for the service prints `No span metrics for <s> between <start> and <end>.` and the services list from `SpanMetricsReader.services`, then exits 0.  `--json` prints `tracing.aggregate.v1`: `service`, `by`, `sort`, `window`, `bucketBoundsMs`, and `groups` of `{key, count, ratePerSecond, errorPercent, p50, p95, p99, maxBucket, exemplarTraceId, exemplarTime}`, where each percentile and `maxBucket` is `{ms, aboveMs}` with exactly one of them set.

**A6. Proof of exemplars, and a fix if needed.**  The integration test in the test plan runs the rendered collector configuration into Mimir 3.2.1 and asks `query_exemplars`.  If no exemplar arrives, the build finds the break and fixes it in this change: the connector's exemplar setting, the `prometheus_remote_write` exporter's exemplar handling in the pinned collector, or Mimir's exemplar limit and where it is set.  It does not add a fallback that reads trace IDs from Tempo.

*Alternative:* `histogram_quantile` in PromQL.  Rejected: it returns the top finite bound for a rank in `+Inf`, which reads as exactly 10 s, and it takes one query for each percentile.

## Risks / Trade-offs

- `increase` extrapolates, so counts are not whole numbers; the table rounds them.  Grafana shows the same values.
- At the stress job's 1% trace sampling, the counts and rates are of sampled spans.  The footer says so, as `tracing services` does.
- The exemplar ring (100,000) is shared by the tenant.  At 100 nodes it turns over in minutes, so a 1h aggregate has exemplars only for groups active near its end.  The docs say so; raising the limit costs ingester memory and is the owner's call.
- An instant query over a long window is neither split nor cached by Mimir; this change's QA extrapolates the 1h cost by window length and series count (PERF-17).
- `--by host` on a 100-node cluster gives at most 100 × 16 × 3 series, one response.

## Test plan

Gradle tiers run on the EC2 build servers, never on the laptop; CI runs both.  Each control is done once by the builder: break the named code, see the test fail, revert.  The integration tests follow the rules of the `tracing-span-metrics` test plan: `OtlpSpans`, `pollUntilOrThrow`, and no warm-up span, so the first flush must carry the data.

| Test | Tier | Control |
|---|---|---|
| `SpanBucketsQuantileTest`: p50/p95/p99 equal hand-computed `histogram_quantile` values; the first bucket interpolates from 0; a rank in `+Inf` is `AboveTop`; max bucket; zero count left out | unit | return the top finite bound for `+Inf` |
| `AggregateQueryTest` (on `RecordingObservabilityHttp`): each `--by` gives its label; cluster, service and `source=""` scoped; a quote in the service is escaped; `time` = window end; range in whole ms; `windowCount` in the bucket query, with no `> 0`; exemplar call has `start`/`end` and the `le` filter of each group's top 2 buckets, from query 1's strings, with `+Inf` escaped; a group with no exemplar is asked once without the `le` filter, and the retry names only those groups | unit | drop the service selector; drop the `le` filter; no retry; no group matcher in the retry |
| `ExemplarResponseTest` (the fixture saved by the integration test): slowest exemplar per group; a group whose top bucket has no exemplar takes the next bucket's; `trace_id` label to 32-digit hex; the exemplar's time kept | unit | take the first exemplar |
| `TracingAggregateTest` (fakes of `SpanMetricsReader`): unknown `--by` (and `service`) lists the valid values; each sort; `>10s` printed; header text; `+N more groups`; the footer's `tracing get` command with the exemplar's window; a window under 1m refused; empty prints services; JSON equals a golden file; redirect refused | unit | sort ascending |
| `SpanMetricsAggregateIntegrationTest` (rendered collector config + Mimir, as `CollectorToBackendsIntegrationTest`): 90 spans of 5 ms, 8 of 500 ms and 2 of 12 s give p50 in (4, 6] ms, p99 `>10s`, max bucket `>10s`; for each rank below the top bucket, `SpanBuckets` equals Mimir's `histogram_quantile` over the same `windowCount` at the same time; `--by host` with spans from hosts A and B gives two groups in the pushed ratio | integration | rename the bucket metric; interpolate from the upper bound |
| `ExemplarsReachMimirIntegrationTest` (same setup): `query_exemplars` returns trace IDs that are among the pushed spans' IDs, decoded by the production parser, and the response is saved once as the unit fixture; one group's slowest span is 12 s, and the `le`-filtered call (with `+Inf`) returns its trace ID | integration | set the connector's `exemplars.enabled` false in the rendered config; drop the regex escape |

## QA for this change (on its PR)

The fixtures F1 to F5 and the common cost rows of `tracing-search`'s QA.  After 15 minutes of the stress job, run `tracing aggregate -s cassandra-easy-stress`, `--by host`, `--sort rate`, `--sort errors` (after F3), `--json | jq`, and `-s neo4j`.  Pass when:

- Each p50, p95 and p99 below `>10s` equals a Grafana Explore instant query at the window's end: `histogram_quantile(q, sum by (le, span_name) (<windowCount>))`, with the `windowCount` text over `traces_spanmetrics_duration_milliseconds_bucket{cluster="<c>",service_name="<s>",source=""}` that `PromQlTest` renders.
- The footer's `tracing get` command opens the exemplar's trace, and `query_exemplars` for the service is not empty (the end-to-end proof).
- `--by host` shows `app0` and `app1`, each with its own count, for `cassandra-easy-stress` and for `qa-synthetic` (whose split is known, so the check does not depend on the scheduler), and `--sort errors` puts the operations with the stopped node's errors first.
- `tracing aggregate -s qa-slow` (F5) prints p99 and max bucket as `>10s`, and its exemplar is one of the 12 s traces, so the escaped `+Inf` filter works on a real Mimir.
- Cost rows: wall time and response bytes with and without the `le` filter; the retry's response bytes; Mimir `stats=all` for `--by host` at `--since 1h`, with the extrapolation line of PERF-17.  Put the commands and output in the PR.
