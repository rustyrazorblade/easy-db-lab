## Context

This change builds on `tracing-search` (see its design): the `tracing` group, `TimeWindowOptions`, the output rules (D5), `SpanMetricsReader` and `MimirQueryService.query(promql, at)` (D6).  The `span_metrics` connector writes `traces_spanmetrics_duration_milliseconds_bucket` with buckets 2 ms to 10 s plus `+Inf`, and the labels listed in that design.  Exemplars are on in the connector, and Mimir allows 100,000 per tenant (`max_global_exemplars_per_user`).  No one has shown an exemplar arriving end to end.

## Decisions

**A1. Two Mimir calls.**  `SpanMetricsReader.aggregate(cluster, service, by, window)`:

1. `sum by (le, status_code, <label>) (increase(traces_spanmetrics_duration_milliseconds_bucket{cluster="<c>", service_name="<s>"}[W]))`, an instant query at the window's end with `W` the window's length.  It gives each group's buckets and, through `status_code`, its errors.
2. `MimirQueryService.exemplars(selector, window)`: `GET /prometheus/api/v1/query_exemplars?query=<selector>&start=&end=` for the same selector.  It returns `ExemplarSeries(labels, exemplars: [(traceId, valueMs, time)])`.

The series stay in Mimir's store, so any window works.  Exemplars live only in the cluster's Mimir ingester memory (a ring of 100,000 for the tenant), so an older window, or one before a Mimir restart, can have none.  The column then prints `-`.

**A2. `--by`.**  It maps to the label: `service`→`service_name`, `operation`→`span_name` (default), `status`→`status_code`, `method`→`http_method`, `route`→`http_route`, `http-status`→`http_status_code`, `db-system`→`db_system`, `host`→`host_name`.  Those are the dimensions the connector writes, and the issue lists them.  An unknown value is a usage error that lists the valid ones.  A series without the label (an `http_route` on a database span) groups under `(none)`.  `--service` is required, as in the issue.

**A3. Honest percentiles.**  `services/tracing/BucketHistogram` (pure) takes one group's cumulative bucket counts, summed over status:

- Bounds come from the `le` labels, not from a constant, so a change to the connector's buckets needs no change here.
- Counts are made monotonic with a running max, as Prometheus does.
- `count` is the `+Inf` bucket.  `rate` is count divided by the window's seconds.  `error%` is the `STATUS_CODE_ERROR` count over the total.
- A quantile q has rank `q × count`.  In the first bucket whose cumulative count reaches the rank, the value is interpolated linearly from the bucket's lower bound (0 for the first) to its upper bound, which is Prometheus's `histogram_quantile` rule, so the numbers match Grafana's panels.  A rank that lands in `+Inf` is `AboveTop(10s)` and prints `>10s`.
- `max bucket` is the smallest bound whose cumulative count equals `count` (`≤800ms`), or `>10s`.
- A group with a count of 0 is left out.

The header says the percentiles come from histogram buckets (2ms to 10s), and that `>10s` means above the top bucket.

**A4. Exemplar per group.**  Each exemplar series is put in its group by the same label.  The group's exemplar is the one with the largest value: the slowest sampled span.  The trace ID is read from the exemplar label `trace_id` and printed as lowercase hex, so `tracing get <id>` takes it as is.

**A5. Sort, limit, output.**  `--sort p99` (default; `>10s` ranks highest), `rate`, or `errors` (error percentage, ties by error count), all descending.  `--limit`/`-n` defaults to 20 groups, with `+N more groups` after them.  Columns: group, count, rate/s, err%, p50, p95, p99, max bucket, exemplar.  No span metrics for the service prints `No span metrics for <s> between <start> and <end>.` and the services list from `SpanMetricsReader.services`, then exits 0.  `--json` prints `tracing.aggregate.v1`: `service`, `by`, `sort`, `window`, `bucketBoundsMs`, and `groups` of `{key, count, ratePerSecond, errorPercent, p50, p95, p99, maxBucket, exemplarTraceId}`, where each percentile and `maxBucket` is `{ms, aboveMs}` with exactly one of them set.

**A6. Proof of exemplars, and a fix if needed.**  The integration test in the test plan runs the rendered collector configuration into Mimir 3.2.1 and asks `query_exemplars`.  If no exemplar arrives, the build finds the break and fixes it in this change: the connector's exemplar setting, the `prometheus_remote_write` exporter's exemplar handling in the pinned collector, or Mimir's exemplar limit and where it is set.  It does not add a fallback that reads trace IDs from Tempo.

*Alternative:* `histogram_quantile` in PromQL.  Rejected: it returns the top finite bound for a rank in `+Inf`, which reads as exactly 10 s, and it takes one query for each percentile.

## Risks / Trade-offs

- `increase` extrapolates, so counts are not whole numbers; the table rounds them.  Grafana shows the same values.
- At the stress job's 1% trace sampling, the counts and rates are of sampled spans.  The footer says so, as `tracing services` does.
- `--by host` on a 100-node cluster gives at most 100 × 16 × 3 series, one response.

## Open questions

- **O1.** The issue lists `service` as a `--by` dimension and requires `--service`, so `--by service` always prints one row.  Recommendation: keep both as written; the owner may make `--service` optional for `--by service`.

## Test plan

Gradle tiers run on the EC2 build servers, never on the laptop; CI runs both.  Each control is done once by the builder: break the named code, see the test fail, revert.

| Test | Tier | Control |
|---|---|---|
| `BucketHistogramTest`: p50/p95/p99 equal hand-computed `histogram_quantile` values; the first bucket interpolates from 0; a rank in `+Inf` is `AboveTop`; a dip in counts is made monotonic; max bucket; zero count left out; bounds from `le` labels | unit | return the top finite bound for `+Inf` |
| `AggregateQueryTest` (on `RecordingObservabilityHttp`): each `--by` gives its label; cluster and service scoped; `time` = window end; range = window length; exemplar call has `start`/`end` | unit | drop the service selector |
| `ExemplarResponseTest` (fixture recorded from Mimir 3.2.1): slowest exemplar per group; `trace_id` label to hex | unit | take the first exemplar |
| `TracingAggregateTest` (fakes): unknown `--by` lists the valid values; each sort; `>10s` printed; header text; `+N more groups`; empty prints services; JSON equals a golden file; redirect refused | unit | sort ascending |
| `SpanMetricsAggregateIntegrationTest` (rendered collector config + Mimir, as `CollectorToBackendsIntegrationTest`): 90 spans of 5 ms, 8 of 500 ms and 2 of 12 s give p50 in (4, 6] ms, p99 `>10s`, max bucket `>10s` | integration | rename the bucket metric |
| `ExemplarsReachMimirIntegrationTest` (same setup): `query_exemplars` returns trace IDs that are among the pushed spans' IDs | integration | set the connector's `exemplars.enabled` false in the rendered config |

Real cluster (in the shared QA run of `tracing-search`): after 15 minutes of the stress job, run `tracing aggregate -s cassandra-easy-stress`, `--by host`, `--sort rate`, `--json | jq`, and `-s neo4j`.  Pass when each p99 matches the Trace RED dashboard's p99 for the same window and operation (both use the same rule), the exemplar column holds trace IDs that `tracing get` opens, `query_exemplars` for the service is not empty (the end-to-end proof), and `--by host` shows `app0`.  Put the commands and output in the PR.
