## Context

The read path exists.  `ObservabilityHttp` sends each request to the control node's private address with the tenant in `X-Scope-OrgID`, through a per-client SOCKS route.  `LokiQueryService` (port in `target-api`) and `MimirQueryService` (root) build on it.  Tempo 3.0.3 serves queries on port 3200 (`Constants.K8s.TEMPO_PORT`).  Clusters in one tenant share Tempo's store and Mimir's store, so each reader also scopes to the cluster, as `logs query` does.  The collector stamps `resource.cluster` (`<name>-<id>`) on every span (`resource/cluster` in the traces pipeline).  Tempo compaction is off and a block is cut each minute, so the block count of a tenant only grows.  This design is the shared base; `tracing-span-metrics`, `tracing-get` and `tracing-aggregate` build on it and do not repeat it.

## Goals / Non-Goals

Goals: `tracing search` (`--sort recent`), the shared window, the shared output rules, `logs query --start/--end`, the help topic, and the Tempo fixes the read path needs (D9).  `tracing services`, the empty-search hint and `--sort duration` are in `tracing-span-metrics`.
Non-goals: cross-cluster reads, reads with no running cluster, TraceQL metrics, the Tempo metrics generator (stays off), a new trace source (trino has none; #1357 tracks it), any retention or deletion of stored data.

## Decisions

**D1. The port is neutral; the query languages live in the adapters.**  `target-api/services/TraceQueryService.kt`:

- `search(request: TraceSearchRequest): Result<TraceSearchResult>`.  `TraceSearchRequest(criteria, window, limit, order)`, `order` is `RECENT` or `ANY`; if task 2.1 finds that Tempo has no newest-first search, `order` is removed from the request and from `TraceQl.render` (TD18).
- `TraceCriteria` is sealed: `Filter(cluster, service, operation, minDuration, maxDuration, errorsOnly, attributes, host)` or `Native(query)`.  `Native` carries the user's raw query unchanged; the port does not name its language.
- `TraceSummary(traceId, start, rootService?, rootOperation?, duration, spanCount?, errorSpanCount?, hosts, moreHosts)`.  `TraceSearchResult(traces, inspectedBytes?)`.  Only `java.time` and Kotlin types.

The port is in `target-api` because a later target can bring its own trace backend (a cloud's managed tracing) and implement it there.  `MimirQueryService` stays in root: no target reads metrics, and moving it is not this change.  All new reader code is in one root package tree, `services/tracing/`: the neutral logic at the top, the Tempo adapter in `services/tracing/tempo/` (`TempoTraceQueryService`, `TraceQl`, `TempoSearchResponse`), the Mimir reader in `services/tracing/mimir/` (`tracing-span-metrics`).  The adapter calls `GET /api/search?q=&start=&end=&limit=&spss=3`; `start` is rounded down and `end` up to whole seconds, so a short window never has equal ends.  *Alternative:* a port that takes a TraceQL string, as `LokiQueryService` takes LogQL.  Rejected: it puts the backend's language in the port, and the get issue needs a structured trace anyway.

**D2. TraceQL from options.**  `TraceQl.render(filter, order)` builds one spanset:
`{ resource.cluster = "<c>" && resource.service.name = "<s>" [&& name = "<op>"] [&& resource.host.name = "<h>"] [&& ."<k>" = <v>]... [&& traceDuration >= 500ms] [&& traceDuration <= 2s] }`, then `&& { resource.cluster = "<c>" && status = error }` with `--errors`, then `| select(resource.host.name)`, then `with(most_recent=true)` when the order is `RECENT`.

- Every string, and every attribute key, goes through the shared `quoteLabelValue` (D10).  Keys always use the quoted form `."<key>"`, so `foo-bar` is not read as a subtraction.
- `--min-duration` and `--max-duration` filter the trace's duration, the number the table shows.  Their grammar is the window's duration grammar (D4).
- `--errors` matches an error span anywhere in the trace (second spanset), as the issue says.
- `--attr k=v`: an integer, a decimal or `true`/`false` is sent unquoted; anything else is a quoted string.  Tempo matches on the stored type, so a string attribute that holds `42` needs `--query`.  The integration test proves this rule, and the help states it.
- `--query` is sent unchanged.  The tenant header still applies; the cluster scope does not, as with `logs query -q`.  `--query` with any filter option fails, naming the options that are set.  The check walks a list of (name, isSet) pairs, so a new option adds one pair.  `--service` is required without `--query`.

**D3. Search output.**  Columns: trace ID, start, root service and operation, duration, spans, an error mark (`!` when `errorSpanCount > 0`), hosts.  Every trace ID is 32 lowercase hex digits.  `TempoSearchResponse` pads a shorter ID on the left, because Tempo is said to strip leading zeros (ADV-1, pending task 2.1).  Padding a 32-digit ID changes nothing, so the code is the same either way; task 2.1 decides only whether the leading-zero fixture row and `tracing get`'s 1-to-31-digit form are kept.  `spans` and the error count come from Tempo's per-trace `serviceStats` (summed).  Hosts are the distinct `resource.host.name` values of up to 3 matched spans: `db0`, `db0+2`, and `db0+2…` when Tempo matched more spans than it returned.  Tempo's literal `<root span not yet received>` maps to null and prints as `<root not received>`.  `--limit`/`-n` defaults to 20.  The footer prints a ready command for the first row through `commands/tracing/TraceGetHint`, the one formatter that search and aggregate share: `easy-db-lab tracing get <id> --start 2026-12-19T17:04:05Z --end 2026-12-19T17:14:05Z`, five minutes either side, as ISO-8601 UTC instants so `TimeParser` reads them back in any zone and on any day.

- `--sort recent` (default), pending task 2.1 (ADV-3).  If the 3.0.3 container accepts `with(most_recent=true)` and it changes which traces come back, the search sends it, the rows are the newest in the window, and QA measures the cost of the full scan (PERF table).  If the hint is refused or has no effect, the search sends no hint, and the footer and docs say `20 recent matches`, not "newest".
- `--sort duration` and the empty-result hint are `tracing-span-metrics` M4 and M5.  Here an empty result prints `No traces matched between <start> and <end>.` and exits 0.
- A search that times out (Tempo, or Mimir in `tracing-span-metrics`) fails with a message that names the window and suggests a shorter `--since` or a narrower filter.

**D4. One time window, one point grammar.**  `target-api/common/TimeWindow.kt` holds only `TimeWindow(start: Instant, end: Instant)`, because the Loki port takes it.  The parser is root `common/TimeParser.kt`, `TimeParser(clock, zone)`, pure, and it is the one point parser in the tool:

- A duration is one or more `<n><unit>`, unit `ms|s|m|h|d|w` (`90m`, `1h30m`).
- A point is `now`, `[+-]<duration>` (from now), an ISO-8601 instant or offset time, a local date-time (read in `zone`), a time of day `HH:mm[:ss]` (today in `zone`), or epoch milliseconds (13 digits or more, year 2001 on).  Shorter digits only, such as `0930`, fail as a usage error that names `HH:mm`, so a typo cannot scan from 1970 (ADV-22).  A local time in a DST gap fails; one in an overlap takes the earlier offset, and the window line prints that offset.
- No option: the last hour.  `--since D`: `[now−D, now]`.  `--start S`: `[S, end or now]`.  `--end E` alone: `[E−1h, E]`, or `[E−D, E]` with `--since D`.  `--since` with `--start` fails.  A start not before its end fails, naming both resolved times and the zone; a time of day later than now is caught here.

`PicoEpochMillisConverter` (`grafana annotate --time`) delegates to `TimeParser.parsePoint`, so `-1h30m` works in both.  `commands/TimeWindowOptions` is a picocli `@Mixin` with `--since` (nullable), `--start` and `--end`, and a default length the owning command sets (1h; `spark logs` sets 1d).  A mixin is not a Koin component, so it holds strings only; the command calls `window.resolve(clock, zone)` in `execute()`, and a parser error becomes a `ParameterException`.  `Clock` and `ZoneId` are Koin bindings in `ServicesModule` (`Clock.systemUTC()`, `ZoneId.systemDefault()`); `BaseKoinTest` keeps `Clock.systemUTC()`; a `fixedTimeModule` (a fixed `Clock` and `America/Los_Angeles`) is loaded by the logs and tracing command tests and their goldens, so no other test reads frozen time (TD19).  `LogsQuery`, `SparkLogs`, `TracingSearch` uses the mixin, as `TracingServices` will (`tracing-span-metrics`); `tracing get` and `tracing aggregate` will.  `LokiQueryService.query(logql, window, limit)` sends `start` and `end` in nanoseconds.  The EMR step lookup passes `TimeWindow.lastBefore(clock.instant(), 1h)`; `TimeWindow.lastBefore(end, length)` is in `target-api`, because `target-aws` cannot see root's parser, and `EMRSparkService` takes a `Clock` constructor parameter (default `Clock.systemUTC()`).

**D5. Output rules.**  These are read-only display commands.  They print with `println()` (one multiline string) and emit no event.  `--json` prints one object made from kotlinx.serialization data classes in `commands/tracing/json/`, every field always present (null when unknown), times as ISO-8601 UTC, durations as `durationMs` doubles, and a `schema` field (`tracing.search.v1` here).  The schemas are documented in `docs/reference/commands.md`.  A changed field is a new schema version.  Text durations print through `commands/tracing/DurationText` (µs below 1 ms, ms below 1 s, then s).  Times print as local `HH:mm:ss`, or `MM-dd HH:mm:ss` when the window crosses midnight in the zone.  Tables print through one `commands/tracing/TextTable` (columns, numbers right-aligned); older tables are not moved.  A backend failure throws `CommandFailedException` naming the backend, the status and the body's first line, so the exit code is non-zero.  On a redirect cluster every tracing command refuses through `requireLocalTelemetryStack`.  Every command is `@RequireProfileSetup @RequiresProxy`.  `logs query` and `spark logs` follow the same rules (D11).

**D6. Span metrics.**  `tracing services`, the empty-search hint, `--sort duration`, `SpanMetricsReader`, `PromQl` and the connector settings are in `tracing-span-metrics`.

**D7. `host.name` on the stress driver's spans.**  The OTel Java agent reports the pod name as `host.name`, and the traces pipeline does not overwrite it, so `--host app0` finds no stress span.  `StressJobManifestBuilder` gives the stress container the `K8S_NODE_NAME` env var (downward API, `spec.nodeName`) that the sidecar already reads, built by one private helper for both, before `JDK_JAVA_OPTIONS`, and adds `host.name=$(K8S_NODE_NAME)` to `-Dotel.resource.attributes`, as the neo4j kit does.

**D8. Help and docs.**  `help/tracing.md` (frontmatter `name: tracing`) holds recipes: "find failing requests", "find one host's traces", "raw TraceQL"; `tracing-span-metrics` adds "which services send spans" and "find the slowest requests".  Every recipe line starts with `easy-db-lab `, so `HelpTopicCommandLinesTest` checks it.  The help says the hosts column shows up to 3 matched spans, and with `--errors` it can show other services' hosts.  The get and aggregate changes add theirs.  `observability.md` gets one line under "CLI access" pointing to `help tracing`.

**D9. Tempo fixes the read path needs.**  Each is a bug in today's configuration, fixed here:

- The search window limit, pending task 2.1 (ADV-5).  The reviewer reports a 168h default for `query_frontend.search.max_duration` that refuses a longer window with a 400.  If the 3.0.3 container refuses an 8-day search, the setting that lifts it (that key set to 0, or the key 3.0.3 uses) goes in here.  If the container accepts it, nothing is added and the 8-day case stays as a guard.  Loki already sets `max_query_length: 0`.
- Long scans.  Task 2.1 dumps `/status/config` from the 3.0.3 container and lists every timeout on the search path (the HTTP write timeout, the frontend and querier search timeouts).  Each is raised to 2m in `tempo.yaml`, and the config test asserts each one (ADV-25).  The tracing calls pass `Constants.Tracing.SEARCH_TIMEOUT` (130 s) to `ObservabilityHttp`, whose read timeout is per call already.  130 s is above Tempo's 2m, so the client sees Tempo's own error first (PERF-14).  Today both sides stop a long scan at 30 s.
- The end cutoff.  Tempo 3.0.3 moves a search end later than 30 s ago back to 30 s ago (`query_frontend.query_end_cutoff`, `ClampDateRangeReq`).  A trace is then not found for 30 s, and a window that starts in the last 30 s has its start replaced by now minus `query_backend_after` (15m), so it returns traces from before the window, or a 400 "start must be before end" when its start falls in the second of the moved end.  `tempo.yaml` sets the cutoff to 0.  Tempo still moves an end past now back to now, so `TempoTraceQueryService` answers a window that starts in the current second or later (`--start now --end +10m`) with no traces and no request.

Task 2.1 confirms each key in the pinned version before the change uses it.  ADV-1, ADV-3 and ADV-5 come from a reviewer's knowledge of Tempo, not from the pinned image, so no code that depends on them is built before task 2.1 records the real behaviour.

**D10. One quoting rule for the query languages.**  `target-api/configuration/QueryQuoting.kt` holds `quoteLabelValue` (escape `\` and `"`, then quote).  `LogQl.quote`, `TraceQl` and `tracing-span-metrics`' `PromQl` call it.

**D11. `logs query` and `spark logs` fail like the tracing commands.**  Today a Loki failure emits an event and returns, so the exit code is 0.  Both commands now print the window with `println` and throw `CommandFailedException` on a failure.  They are read-only display commands, so `Event.Logs` (`QueryInfo`, `QueryFailed`, `QueryTips`, `NoLogsFound`, its only members) and `Event.Emr.StepQueryFailed`, `StepQueryTips` and `StepNoLogsFound` (used only by `SparkLogs`) are deleted, and `events/CLAUDE.md` drops the `Logs` domain.

## Risks / Trade-offs

- Tempo 3.0.3's response shapes (`serviceStats`, `durationMs` omitted below 1 ms, the attribute shape, `metrics.inspectedBytes`, `most_recent`, quoted attribute names) are checked by the integration test against the pinned image, which decodes the live response with the production parser.
- A default search reads every block of the tenant in the window, other clusters' too, because of `most_recent`.  The 1h default keeps it small; this change's QA records the bytes Tempo inspected and the extrapolation to 100 nodes.

## Test plan

Every Gradle tier runs on the EC2 build servers, never on the laptop.  CI runs both.  Each control is done once by the builder: break the named code, see the test fail, revert.  A control that cannot apply in the branch task 2.1 picks (no hint, no window limit) is recorded in the PR with the reason, so a missing control is not read as a passed one (T18).  Every integration test builds its spans with the typed `OtlpSpans` builder (task 2.0) and polls with `pollUntilOrThrow`.  No fixed sleeps, and no warm-up spans.

| Test | Tier | Control |
|---|---|---|
| `TimeParserTest`: default hour; `now`; `+`/`-` durations; `1h30m`; ISO instant; offset time; local date-time in `America/Los_Angeles`; time of day is today; 13-digit epoch millis; `0930` refused naming `HH:mm`; DST gap refused; overlap takes the earlier offset; `--end` alone; `--end` with `--since`; `--since`+`--start` refused; start≥end refused naming the zone; later time of day refused; bad unit refused | unit | drop the since/start check; use UTC instead of `zone` |
| `PicoEpochMillisConverterTest`: `-1h30m` and epoch millis still parse | unit | keep the old regex |
| `TraceQlTest`: each option renders; `--errors` adds the second spanset; quotes and backslashes escaped in values and keys; `foo-bar` key quoted; attr typing; `most_recent` only for `RECENT` (if 2.1 keeps the hint); every filter holds the cluster clause | unit | remove the cluster clause |
| `TraceGetHintTest`: the printed command parses back through `TimeParser` (in `America/Los_Angeles`, across midnight) to the trace's window ±5m | unit | print local `HH:mm:ss` |
| `TempoTraceQueryServiceTest` (on `RecordingObservabilityHttp`): port 3200; `start` rounded down and `end` up, in seconds; `limit`; `spss=3`; the 130 s search timeout is passed; a window that starts in the current second or later sends no request and finds nothing, and one that starts the second before is sent | unit | send milliseconds; drop the start check |
| `TempoSearchResponseTest`: the fixture maps to `TraceSummary`; a 30-digit ID is padded to 32; missing `durationMs` is 0; `serviceStats` summed; the literal no-root string is null; `matched > 3` sets `moreHosts` | unit | remove the padding |
| `TracingSearchTest` (fakes, no Mockito `Result` stubs): service required; `--query` with filters refused naming them; an empty result prints the window and exits 0; the `tracing get` footer command; the midnight date form; timeout message names the window; JSON equals a golden file; redirect refused; backend failure exits non-zero | unit | remove the empty-result hint |
| `LogsQueryTest`, `SparkLogsTest`: `--start/--end` reach Loki as the window; `--since` with `--start` refused; a Loki failure exits non-zero; `spark logs` defaults to 1d | unit | pass the default window; return on failure |
| `EMRSparkServiceTest`: the step lookup's window ends at the fixed clock and is 1h long | unit | pass `now − 1d` |
| `DefaultLokiQueryService` test: `start`/`end` in nanoseconds, no `since` | unit | send `since` |
| `StressJobManifestBuilderTest` + golden Jobs: `K8S_NODE_NAME` precedes `JDK_JAVA_OPTIONS` in the stress container; `host.name=$(K8S_NODE_NAME)` in the agent's attributes | unit | reorder the env |
| Tempo config test: the window limit setting (if 2.1 needs one) and every search-path timeout task 2.1 lists | unit | remove the setting |
| `TempoTraceQueryServiceIntegrationTest` (Tempo 3.0.3 + LocalStack, `ObservabilityBackends.startTempo`, `ContainerObservabilityHttp`): spans of clusters A and B in tenant T and of tenant U; filter returns only A; `serviceStats` and host filled; `--errors` finds an error in another service; duration filter; native query sees A and B but not U; spans older than the window excluded; old and new traces with limit 1 and `RECENT` give the new one; an int attribute, a string attribute and a numeric-looking string attribute match as D2 says; an 8-day window is accepted | integration | remove the cluster clause; drop the tenant header; send no `start`/`end` (the old trace appears); drop `most_recent`; quote every value; remove `max_duration` |
| `LokiWindowIntegrationTest` (Loki 3.7.8): lines 2h and 10m old; window `[-3h,-1h]` returns only the old line; a 31-day window is accepted | integration | send `since=1h` |

## QA fixtures (defined once; every tracing change's QA uses them)

Each tracing change runs its own real-cluster QA on its own PR, before the PR is marked ready, on a fresh cluster built from these fixtures.  Each records its commands, output and cost rows in its PR.

- F1. The cluster: 3 db, 2 app, control, a running OpenSearch domain, tagged `embark_offhours=off`.
- F2. Workloads: the Cassandra stress job (KeyValue, 15 min, two jobs), the neo4j kit driven over HTTP Cypher, and sysbench.  The stress Job selects only `type=app` and has no anti-affinity, so after both jobs start, the run records `kubectl get pods -o wide` through the workspace wrapper.  If both drivers are on one node, it stops one job and starts it again until they are on app0 and app1 (T15).
- F3. Errors: while stress runs, stop Cassandra on one db node for 2 minutes with stress at CL ALL.
- F4. The synthetic trace: one trace of service `qa-synthetic`, pushed through the control node's collector (OTLP/HTTP, port 4318, with the workspace `curl` wrapper), with no span of that service before it.  A root with 240 children of one operation, each with 2 children, plus a sequential pair under the root that starts after the fan-out ends (a 300 ms call, then a 20 ms retry that is the last span to end), one error span, and the children split between hosts app0 and app1.  That is 723 spans.
- F5. The slow traces: 100 one-span traces of service `qa-slow`, 98 of 5 ms and 2 of 12 s, pushed the same way.
- The `jq` script that builds F4 and F5 is checked into this change's PR as `test-plans/tracing-synthetic-trace.md`, and later changes reuse it.
- Cost rows, common to every change: wall time and response bytes of each command; Tempo and Mimir container memory and CPU before and during; `tempo_discarded_spans_total` and the collector's failed-send counters unchanged; one line that extrapolates the bytes scanned to a 100-node rate.

## QA for this change (on its PR)

Fixtures F1 to F4.  Pass when:

- `tracing search -s cassandra-easy-stress` (`--sort recent`), `--operation`, `--min-duration`/`--max-duration`, `--attr` (an int and a string attribute), `--json | jq`, and the footer's `tracing get` command all work, and the IDs open in Grafana.  The footer says "newest" or "recent matches" as task 2.1 chose.
- Every row of `--host app1` has host app1, and `--host db1` on stress prints the no-traces line.  The same checks pass on `qa-synthetic`, so the 2-host proof does not depend on the scheduler.
- Every `--errors` row (after F3) has `!`, and Grafana shows an error span in each.
- A raw `--query '{ resource.service.name = "qa-synthetic" }'` returns the synthetic trace, and `--query` with `-s` is refused naming `--service`.
- `tracing search -s sysbench` and `-s opensearch` print the no-traces line and exit 0, with `opensearch status` beside them showing the domain up.
- `logs query --start -30m --end -10m` returns only lines in that range.  Then Loki is scaled to 0 replicas with the workspace `kubectl` wrapper, `logs query` exits non-zero, Loki is scaled back to 1, and `logs query --since 2m` returns new lines (T20).
- Cost rows: Tempo's `inspectedBytes` and `inspectedTraces` for the default search, `--errors` with no errors, and `--since 6h`.
