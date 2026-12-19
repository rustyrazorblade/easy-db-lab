## Context

The read path exists.  `ObservabilityHttp` sends each request to the control node's private address with the tenant in `X-Scope-OrgID`, through a per-client SOCKS route.  `LokiQueryService` (port in `target-api`) and `MimirQueryService` (root) build on it.  Tempo 3.0.3 serves queries on port 3200 (`Constants.K8s.TEMPO_PORT`).  Clusters in one tenant share Tempo's store and Mimir's store, so each reader also scopes to the cluster, as `logs query` does.  The collector stamps `resource.cluster` (`<name>-<id>`) on every span (`resource/cluster` in the traces pipeline), and the `span_metrics` connector writes `traces_spanmetrics_calls_total` and `traces_spanmetrics_duration_milliseconds_*`, labelled `cluster`, `service_name`, `span_name`, `span_kind`, `status_code`, `host_name`, `http_method`, `http_route`, `http_status_code` and `db_system`.  This design is the shared base; `tracing-get` and `tracing-aggregate` build on it and do not repeat it.

## Goals / Non-Goals

Goals: `tracing services`, `tracing search`, the shared window, the shared output rules, `logs query --start/--end`, the help topic.
Non-goals: cross-cluster reads, reads with no running cluster, TraceQL metrics, the Tempo metrics generator (stays off), a new trace source.

## Decisions

**D1. The port is neutral; TraceQL lives in the adapter.**  `target-api/services/TraceQueryService.kt`:

- `search(request: TraceSearchRequest): Result<List<TraceSummary>>`.  `TraceSearchRequest(criteria, window, limit)`.
- `TraceCriteria` is sealed: `Filter(cluster, service, operation, minDuration, maxDuration, errorsOnly, attributes, host)` or `Native(query)`.  `Native` carries the user's raw query unchanged; the port does not name its language.
- `TraceSummary(traceId, start, rootService?, rootOperation?, duration, spanCount?, errorSpanCount?, hosts)`.  Only `java.time` and Kotlin types.

The Tempo adapter is root `services/tempo/TempoTraceQueryService` over `ObservabilityHttp`, with `TraceQl` (the query builder) and `TempoSearchResponse` (kotlinx.serialization, `ignoreUnknownKeys`).  It calls `GET /api/search?q=&start=&end=&limit=&spss=3` (seconds).  The port has no Tempo, AWS or OTLP type.  *Alternative:* a port that takes a TraceQL string, as `LokiQueryService` takes LogQL.  Rejected: it puts the backend's language in the port, and the get issue needs a structured trace anyway.

**D2. TraceQL from options.**  `TraceQl.render(filter)` builds one spanset:
`{ resource.cluster = "<c>" && resource.service.name = "<s>" [&& name = "<op>"] [&& resource.host.name = "<h>"] [&& .<k> = <v>]... [&& traceDuration >= 500ms] [&& traceDuration <= 2s] }`, then `&& { resource.cluster = "<c>" && status = error }` with `--errors`, then `| select(resource.host.name)`.

- `--min-duration` and `--max-duration` filter the trace's duration, the number the table shows.  Their grammar is the window's duration grammar (D4).
- `--errors` matches an error span anywhere in the trace (second spanset), as the issue says.
- `--attr k=v`: the key must match `[A-Za-z0-9_.:-]+`.  An integer, a decimal or `true`/`false` is sent unquoted; anything else is a quoted string.  The help says to use `--query` for other typing.
- Every string is escaped (`\` and `"`).
- `--query` is sent unchanged.  The tenant header still applies; the cluster scope does not, as with `logs query -q`.  `--query` with `--service`, `--operation`, `--min-duration`, `--max-duration`, `--errors`, `--attr` or `--host` fails, naming them.  `--service` is required without `--query`.

**D3. Search output.**  Columns: trace ID, start (local time), root service and operation, duration, spans, an error mark (`!` when `errorSpanCount > 0`), host.  `spans` and the error count come from Tempo's per-trace `serviceStats` (summed); host is the distinct `resource.host.name` values of the matched spans (`db0`, or `db0+2`).  A root span Tempo has not received prints as `<root not received>`.  `--limit`/`-n` defaults to 20.  `--sort recent` (default) keeps Tempo's order, newest first.  `--sort duration` asks Tempo for 500 traces (`Constants.Tracing.DURATION_SORT_SAMPLE`), sorts by duration on the client and prints the top `--limit`; the footer says `slowest 20 of a sample of 500 traces`.  An empty result prints `No traces matched between <start> and <end>.` and the services with spans in the window (D6), so "no traces" and "wrong name" differ.  With no service at all it says `No service sent spans in this window`, and that Cassandra and a managed OpenSearch domain send none; the spans come from the stress job's driver and from kits that send OTLP.  An empty result exits 0.

**D4. One time window.**  `target-api/common/TimeWindow.kt`: `TimeWindow(start: Instant, end: Instant)`, and `TimeWindowParser(clock, zone)`, pure:

- A duration is one or more `<n><unit>`, unit `ms|s|m|h|d|w` (`90m`, `1h30m`).
- A point is an ISO-8601 instant or offset time, a local date-time (read in `zone`), a time of day `HH:mm[:ss]` (today in `zone`), or `-<duration>` (now minus it).
- No option: the last hour.  `--since D`: `[now−D, now]`.  `--start S`: `[S, end or now]`.  `--end E` alone: `[E−since, E]`, with `since` defaulting to 1h.  `--since` with `--start` fails.  A start not before its end fails, naming both resolved times and the zone; a time of day later than now is caught here.

`commands/TimeWindowOptions` is a picocli `@Mixin` with `--since` (nullable, so "set by the user" is known), `--start` and `--end`.  It turns a parser error into a `ParameterException` (usage error, non-zero exit).  `LogsQuery`, `TracingSearch` and `TracingServices` use it; `tracing get` and `tracing aggregate` will.  `LokiQueryService.query(logql, window, limit)` sends `start` and `end` in nanoseconds, so `logs query` and the other Loki readers share one rule.  `spark logs --since` parses through `TimeWindowParser`; the EMR step lookup passes the last hour.

**D5. Output rules.**  These are read-only display commands.  They print with `println()` (one multiline string) and emit no event.  `--json` prints one object made from kotlinx.serialization data classes in `commands/tracing/json/`, every field always present (null when unknown), times as ISO-8601 UTC, durations as `durationMs` doubles, and a `schema` field (`tracing.search.v1`, `tracing.services.v1`).  The schemas are documented in `docs/reference/commands.md`.  A changed field is a new schema version.  Text durations print through one formatter, `commands/tracing/DurationText` (µs below 1 ms, ms below 1 s, then s), and times as local `HH:mm:ss`.  A backend failure throws `CommandFailedException` naming the backend, the status and the body's first line, so the exit code is non-zero.  On a redirect cluster every tracing command refuses through `requireLocalTelemetryStack`.  Every command is `@RequireProfileSetup @RequiresProxy`.

**D6. `tracing services` reads span metrics.**  `services/tracing/SpanMetricsReader` (root, on `MimirQueryService`) runs two instant queries at the window's end, range `[<end−start>s]`:

1. `sum by (service_name, span_name) (increase(traces_spanmetrics_calls_total{cluster="<c>"}[W]))`, the span counts;
2. `count by (service_name, span_name) (last_over_time(traces_spanmetrics_calls_total{cluster="<c>"}[W]))`, the pairs present.

A pair in the second and not the first (one flush in the window) prints its count as `-`.  The table lists each service with its span count and its ten busiest operations, then `+N more`; `--json` lists every operation.  `--limit` (default 20) caps the services.  `MimirQueryService.query(promql, at: Instant)` adds the `time` parameter.  The counts match Grafana's span-metric panels; at the stress job's 1% trace sampling they are 1% of requests, and the footer says counts are spans sent, not requests.  *Alternative:* Tempo's tag-values API.  Rejected: it has no counts, and the operation names need one call per service.  TraceQL metrics are out of scope.

**D7. `host.name` on the stress driver's spans.**  The OTel Java agent reports the pod name as `host.name`, and the traces pipeline does not overwrite it, so `--host app0` finds no stress span.  `StressJobManifestBuilder` adds `NODE_NAME` (downward API, `spec.nodeName`) to the stress container before `JDK_JAVA_OPTIONS`, and adds `host.name=$(NODE_NAME)` to `-Dotel.resource.attributes`, as the neo4j kit does.  Span-metric series of stress then carry `host_name="app0"` too.

**D8. Help and docs.**  `help/tracing.md` (frontmatter `name: tracing`) holds recipes: "which services send spans", "find slow or failing requests", "find one host's traces", "raw TraceQL".  The get and aggregate changes add theirs.  `observability.md` gets one line under "CLI access" pointing to `help tracing`.  The command is named `tracing`, so its usage footer points to the topic with no code change.

## Risks / Trade-offs

- Tempo 3.0.3's search response shape (`serviceStats`, `durationMs` omitted below 1 ms, span attributes) is checked only by the integration test against the pinned image.  Task 2.1 records a real response as the unit fixture first.
- A search scans every block of the tenant in the window, other clusters' too.  The default window (1h) and limit (20) keep it small.
- Span counts from `increase` miss the first 15s flush of a new series.  The same holds for Grafana.

## Open questions

- **O1.** The trino kit sets no Trino tracing exporter, so trino-loadtest `--traceparent` produces no span in Tempo.  The epic's QA scope expects real traces from it.  Recommendation: the owner decides whether the trino kit gains `tracing.enabled=true` with an exporter to the node collector (a new trace source, so not added here).
- **O2.** D7 changes the stress job's resource attributes, which the issue does not name.  It is what makes `--host app0` work for the main QA workload.  Recommendation: keep it.

## Test plan

Every Gradle tier runs on the EC2 build servers, never on the laptop.  CI runs both tiers.  Each control is done once by the builder: break the named code, see the test fail, revert.

| Test | Tier | Control |
|---|---|---|
| `TimeWindowParserTest`: default hour; ISO instant; offset time; local date-time in a fixed `America/Los_Angeles` clock; time of day is today; `-90m`; `1h30m`; `--end` alone; `--since`+`--start` refused; start≥end refused naming the zone; later time of day refused; bad unit refused | unit | drop the since/start check; use UTC instead of `zone` |
| `TraceQlTest`: each option renders; `--errors` adds the second spanset; quotes and backslashes escaped; attr typing; every filter holds the cluster clause | unit | remove the cluster clause |
| `TempoSearchResponseTest`: the recorded Tempo fixture maps to `TraceSummary`; missing `durationMs` is 0; `serviceStats` summed; missing root is null | unit | sum only the first service |
| `SpanMetricsReaderTest` (on `RecordingObservabilityHttp`): both queries scoped to the cluster, `time` = window end, range = window length; presence-only pair has a null count | unit | drop `time` |
| `TracingSearchTest` (fakes, no Mockito `Result` stubs): service required; `--query` with a filter refused; `--sort duration` asks for 500 and prints the top N with the sample footer; empty prints services; empty with none prints the source hint; JSON equals a golden file; redirect refused; backend failure exits non-zero | unit | remove the empty-result hint |
| `TracingServicesTest`: table and JSON goldens; `+N more`; `--limit` | unit | ignore `--limit` |
| `LogsQueryTest`: `--start/--end` reach Loki as the window; `--since` with `--start` refused | unit | pass the default window |
| `DefaultLokiQueryService` test: `start`/`end` in nanoseconds, no `since` | unit | send `since` |
| `StressJobManifestBuilderTest` + golden Jobs: `NODE_NAME` precedes `JDK_JAVA_OPTIONS`; `host.name=$(NODE_NAME)` in the agent's attributes | unit | reorder the env |
| `TempoTraceQueryServiceIntegrationTest` (Tempo 3.0.3 + LocalStack, `ObservabilityBackends.startTempo`, `ContainerObservabilityHttp`): spans of clusters A and B in tenant T and of tenant U; filter returns only A; `serviceStats` and host filled; `--errors` finds an error in another service; duration filter; native query sees A and B but not U; spans older than the window excluded | integration | remove the cluster clause; drop the tenant header |
| `SpanMetricsServicesIntegrationTest` (rendered collector config + Mimir, as `CollectorToBackendsIntegrationTest`): spans through the collector give counts and operations by the real metric and label names | integration | rename the metric in the reader |
| `LokiWindowIntegrationTest` (Loki 3.7.8): lines 2h and 10m old; window `[-3h,-1h]` returns only the old line | integration | send `since=1h` |

Real cluster (QA before each PR is marked ready; one plan shared by the three changes): 3 db, 1 app, control, OpenSearch domain.  Workloads: a Cassandra stress job (KeyValue, 15 min); the neo4j kit driven over HTTP Cypher; trino with trino-loadtest `--traceparent`; sysbench.  Pass when: `tracing services` lists `cassandra-easy-stress` and `neo4j` with operations; `tracing search -s cassandra-easy-stress` with `--sort duration`, `--errors`, `--host app0` and `--json | jq` returns rows whose trace IDs open in Grafana; `tracing search -s sysbench` and `-s opensearch` print the no-traces line and the service list and exit 0 while the domain runs; `logs query --start -30m --end -10m` returns only lines in that range.  The trino row records what Tempo holds for the loadtest: the trino kit sets no Trino tracing exporter today (`tracing.enabled`), so `--traceparent` alone gives no span, and the owner decides whether the kit gains one (open question O1).
