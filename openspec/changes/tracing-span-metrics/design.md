## Context

This change builds on `tracing-search` (see its design): the `tracing` group, `TimeWindowOptions`, the output rules (D5), `TracingSearch`, `QueryQuoting` (D10) and `TraceGetHint`.  The collector's `span_metrics` connector writes `traces_spanmetrics_calls_total` and `traces_spanmetrics_duration_milliseconds_bucket` (buckets 2 ms to 10 s plus `+Inf`) each 15 s through `prometheus_remote_write`, labelled `cluster`, `service_name`, `span_name`, `span_kind`, `status_code`, `host_name`, `http_method`, `http_route`, `http_status_code` and `db_system`.  The counters are cumulative and start at 0 when the connector first sees a series.  Mimir sets no series limit per tenant (`max_global_series_per_user: 0`).

## Decisions

**M1. One counting rule (zoom-out of ADV-20 and T16).**  Remote write carries no created timestamp, so `increase` takes a new series' first sample as its baseline.  The build found that the connector (collector 0.161.0) writes a new calls series with a 0 first sample, so `increase` counts it, but a new duration-histogram series starts at its first value.  A histogram series born in the window loses its first flush, and a one-burst series reads 0.  The round-1 `metrics_expiration: 5m` made this common: each burst after 5 idle minutes starts a new series, and a series reborn inside the window with its old value also reads 0.  Two fixes were compared:

- (a) Fix the abstraction: discover what exists from Tempo (tag values of `resource.service.name` and `name` over the window), and use Mimir only for counts.  It fixes the service list only: the counts, the duration floor and `tracing aggregate` still read 0 for a burst.  It costs 1 + N full-window scans on the single Tempo pod for each `tracing services` (one per service for its operations), where Mimir answers one instant query.  Tag-value responses are capped, which adds a truncation case.
- (b) Fix the counting in one place.  `PromQl.windowCount(selector, window)` renders, for raw series before any `sum by`:

  `(last_over_time(S[W]) unless last_over_time(S[1m] offset W)) or increase(S[W])`

  A series with no sample in the minute before the window was born in the window.  Its counter started at 0, so its last value is its exact count.  Every other series uses `increase`.  The callers then `sum by` and keep `> 0`.

Pick (b), with no connector expiry (M6).  One function holds the counter rule, and `tracing services`, the empty-search hint, the floor and `tracing aggregate` all call it, so the whole class of bug is closed in one place.  It adds no Tempo load, and the count of a new series is exact.  With no expiry, the connector re-sends every series each 15 s until it restarts, so "a sample in the minute before the window" is reliable and no series is reborn inside a window.  A collector restart resets the counters, and `increase` reads that as a reset, as Grafana does.  Known limit (ADV-28): a series with no sample in the minute before the window (a collector restart, or a producer that paused over a minute at the boundary) reads as born, and its last value also counts spans sent before the window, so the count is too high.  The docs and `help tracing` state it.  *Rejected inside (b):* keep the 5m expiry and add more arms; a reborn series that was still sent at the window start cannot be told from a flat one.

**M2. The reader.**  `services/tracing/SpanMetricsReader` is an interface with neutral types; commands depend on it, so their tests use a plain fake.  `services/tracing/mimir/MimirSpanMetricsReader` implements it on `MimirQueryService`:

- `services(cluster, window): Result<List<ServiceSpans>>`.
- `buckets(query: BucketQuery): Result<List<SpanBuckets>>`, with `BucketQuery(cluster, service, window, operation?, host?, by?)`.  One private function builds the bucket selector for every caller: `cluster`, `service_name`, `source=""`, plus `span_name` and `host_name` when set.  `by` adds a label to the `sum by`.
- Every query is an instant query at the window's end over `<n>ms`, the window length in whole milliseconds, through `windowCount`.  A window under 1m fails here, once, for every caller (two 15 s flushes are needed).
- Every call passes `Constants.Tracing.METRICS_TIMEOUT` (130 s today, above Mimir's 2m querier default; its KDoc gives that reason), apart from `SEARCH_TIMEOUT`, which follows Tempo (TD21).  A timeout fails with the D3 timeout message of `tracing-search`.  `MimirQueryService.query(promql, at: Instant? = null, timeout)` sends `time` only when set; bind `DefaultMimirQueryService` in `ServicesModule`.

`services/tracing/SpanBuckets` (pure) is the one reader of a bucket series: bounds from the `le` labels, kept as the label strings and as numbers, so a change to the connector's buckets needs no change here; counts made monotonic with a running max; `count` is the `+Inf` bucket; `countAtOrAbove(bound)`.  `tracing-aggregate` adds the quantiles to it.

**M3. `tracing services`.**  `sum by (service_name, span_name) (windowCount(traces_spanmetrics_calls_total{cluster="<c>", source=""})) > 0`.  `source=""` keeps out Tempo-generator series, as every dashboard does.  The table lists each service with its span count and its ten busiest operations, then `+N more`; `--json` (`tracing.services.v1`) lists every operation.  `--limit` (default 20) caps the services.  At the stress job's 1% trace sampling, the footer says counts are spans sent, not requests.

**M4. The empty-search hint.**  When `tracing search` returns nothing, it prints `No traces matched between <start> and <end>.` and then the services from `services` over the window, at least the last minute before its end, so "no traces" and "wrong name" differ.  With no service, it says `No service sent spans in this window`, that Cassandra and a managed OpenSearch domain send none today, and that the spans come from the stress job's driver and from kits that send OTLP.  If QA (right after `up`) sees a `cassandra` service, the text changes in this change.  An empty result exits 0.  If the service read fails, the no-traces line prints first, then `service list unavailable: Mimir <status>`, and the exit code is non-zero.

**M5. `--sort duration`.**  `services/tracing/DurationFloor` (pure) picks the floors; `TracingSearch` runs them:

- The buckets are read with the filters span metrics can express: `--operation` as `span_name`, `--host` as `host_name`.  Only bounds at or below `--max-duration` are candidates.
- Step 1: the highest bucket lower bound with at least `--limit` spans at or above it.  With `--errors` or `--attr` (no span-metric label), step 1 needs 10 × `--limit` spans instead.
- Step 2: the highest bound with at least 10 × `--limit` spans, if lower than step 1.  Step 3: no floor, only `--min-duration`.
- The search sends `traceDuration >= b` (the larger of `b` and `--min-duration`), `limit=500` (`Constants.Tracing.DURATION_SORT_SAMPLE`) and no `most_recent`.  It stops at the first step with `--limit` traces.  At most 3 Tempo calls share one deadline, `SEARCH_TIMEOUT`, measured with the Koin `Clock`, and each call gets the time left (T24).
- A trace that holds a span of at least `b` lasts at least `b`, so a step that returns fewer than 500 is exact above `b`.  The footer says `slowest 20 of 143 traces >= 800ms`, `slowest 20 of a sample of 500 traces >= 800ms`, `slowest 3 of 3; no floor`, or `slowest 20 of a sample of 500 traces; no floor` when step 3 hits the cap (PERF-19).  At the deadline it prints what it found and `stopped after 2 searches at >= 800ms`.
- No buckets in the window goes to step 3 at once.  A Mimir failure fails non-zero, naming Mimir.  `--limit` above 500 fails.  With `--query` there is no floor, and the footer says `slowest 20 of a sample of 500; no floor with --query`.

**M6. The connector.**  The `span_metrics` connector keeps its default: no `metrics_expiration` (M1).  The round-1 reason for the expiry was growth: each stress JVM adds its series set, about 200 with buckets, for the life of the cluster.  100 runs give about 20,000 active series, which this tenant's Mimir accepts with no limit, and clusters are ephemeral.  `host.name` goes into `resource_metrics_key_attributes` if the host test shows that spans of one service from two hosts share one series.  With `service.name` as the only key attribute, the connector also keeps the first resource's other attributes (`job_name`, user tags) for the series; no tracing command reads them, and QA checks it (ADV-29).

**M7. `PromQl`.**  Root `services/PromQl`, beside its port `MimirQueryService`, so `metrics stream` and later PromQL callers do not reach into a tracing package (TD20).  `windowCount` is a counter rule and stays on it.  It holds a selector of matchers quoted through `QueryQuoting.quoteLabelValue`, `windowCount`, `sum by`, and `regexAlternation(values)`, which escapes each value by RE2's `QuoteMeta` rules before quoting, so `+Inf` and `1.4` are literal.  `StreamMetric` builds its selector through it.

## Risks / Trade-offs

- Span metrics are instant queries over the whole window, which Mimir neither splits nor caches, and `windowCount` reads each series twice.  QA records `samplesProcessed` and the series count at 1h and extrapolates them by window length and to 100 stress runs (PERF-17); if that line is over a few seconds, a follow-up sums daily range steps.
- A collector restart inside the window undercounts the new values that `increase` cannot see as a reset.  Grafana has the same limit.

## Test plan

Gradle tiers run on the EC2 build servers, never on the laptop; CI runs both.  Each control is done once by the builder: break the named code, see the test fail, revert; a control that cannot apply is recorded in the PR with the reason.  Integration tests build spans with `OtlpSpans` and poll Mimir with `pollUntilOrThrow`.  No test pushes a warm-up span: the first flush must carry the data.

| Test | Tier | Control |
|---|---|---|
| `PromQlTest`: a quote and a backslash in a label value are escaped; `windowCount` renders both arms around the raw selector; `regexAlternation` gives `\\+Inf` and `1\\.4` | unit | remove the escape; drop the `unless` arm |
| `MimirSpanMetricsReaderTest` (on `RecordingObservabilityHttp`): cluster and `source=""` scope; `time` = window end; range in whole ms; `windowCount` in both queries; `span_name` and `host_name` only when set; a window under 1m refused; the timeout passed | unit | plain `increase` |
| `SpanBucketsTest`: bounds from `le` strings; a dip made monotonic; `+Inf` is the count; `countAtOrAbove` | unit | no running max |
| `DurationFloorTest`: step 1 bound; `--operation` and `--host` reach the bucket query; no candidate above `--max-duration`; `--errors` needs 10 × `--limit`; at most 3 searches, step 3 has no floor; step 3 at the 500 cap prints the no-floor sample footer; the deadline stops the loop with its footer, on a fake `Clock` that moves forward on each search; no buckets goes to step 3; a Mimir failure is non-zero; the larger of floor and `--min-duration`; every footer form; `--limit 501` refused | unit | an unbounded loop; ignore `--max-duration`; print the exact footer at the cap |
| `TracingServicesTest`: table and JSON goldens; `+N more`; `--limit` | unit | ignore `--limit` |
| `TracingSearchTest`, hint cases (fakes): empty prints services; none prints the source hint; Tempo empty then Mimir failure prints both lines and exits non-zero | unit | remove the hint |
| Collector config test: the rendered `span_metrics` connector sets no `metrics_expiration` | unit | the behaviour case below |
| `SpanMetricsServicesIntegrationTest` (rendered collector config + Mimir, as `CollectorToBackendsIntegrationTest`); cases (1) to (3) check the calls counter and the duration histogram's `+Inf` bucket: (1) one burst of 7 spans in one flush gives the service, its operation and a count of 7; (2) a new service sends 3 spans, then 4 more after its first sample is in Mimir, and the count is exactly 7, beside an old series that grows by a known count (the sum is exact) (T23, ADV-27); (3), (4) the `increase` arm is under test, so each polls Mimir until the scenario's own first span has a sample, reads its timestamp `t1` and starts the window at `t1 + 1s`, so the offset arm always sees a sample (T22): (3) a second span pushed 60 s after the first (at least 2 flushes past the control's expiry), inside the window, is listed; (4) with no second span, the window is empty; spans of one service from hosts A and B give two `host_name` series in the pushed ratio | integration | drop the `unless` arm (1: the histogram count missing; the host case too; the calls counter starts at 0, so its count stays right); `or` to `+` (2 above 7); render `metrics_expiration: 20s` (3: the reborn histogram series reads 1, 1 through `increase`, so its count is missing; 4 times out, its series gone); drop the `> 0` (4 listed); today's key attributes (host case) |
| `DurationSortIntegrationTest` (collector + Tempo + Mimir): 1,000 fast traces and 5 slow ones; `--sort duration -n 5` returns the 5 slow ones; with `--operation` of the fast operation, it returns 5 fast ones in at most 3 searches | integration | drop the floor |

## QA for this change (on its PR)

The fixtures F1 to F4 and the common cost rows of `tracing-search`'s QA.  Pass when:

- Right after `up`, before any workload: `tracing services` and `tracing search -s x` print the "no service sent spans" hint.
- After F2 and F3: `tracing services` lists `cassandra-easy-stress` and `neo4j` with operations; after F4, it lists `qa-synthetic` with 723 spans (one burst, no warm-up).
- `tracing search -s sysbench` and `-s opensearch` print the no-traces line and the service list, exit 0, and the hint names a managed OpenSearch domain.
- `tracing search -s cassandra-easy-stress --sort duration -n 5` prints rows slowest first with the floor footer, and `--sort duration --host app1` and `--sort duration --errors` finish in at most 3 searches.
- Cost rows: for `--sort duration`, alone and with `--host app1`, the number of Tempo calls, each call's `inspectedBytes`, and Tempo memory during the loop; Mimir `stats=all` for `tracing services` at `--since 1h` (`samplesProcessed` and series count), with the extrapolation line of PERF-17.
- ADV-29: for the two stress jobs, read `group by (job_name, host_name) (traces_spanmetrics_calls_total{service_name="cassandra-easy-stress"})`.  If spans from two resources share one `job_name` value, the QA agent files a P2 bug (span metrics carry a stale `job_name`), not fixed in this epic.
