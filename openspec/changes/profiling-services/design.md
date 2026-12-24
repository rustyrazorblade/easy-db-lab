## Context

Pyroscope `grafana/pyroscope:2.3.1` runs on the control node, port 4040 (`Constants.K8s.PYROSCOPE_PORT`), with `multitenancy_enabled: true` and `architecture_storage: v2`, so every read carries `X-Scope-OrgID`.  Clusters in one tenant share its store.  `ObservabilityHttp` already sends each request to the control node's private address with the tenant header, through the per-client SOCKS route, with a per-call timeout.  The tracing group (`commands/tracing/`, `TraceQueryService` in `target-api`, its Tempo adapter in `services/tracing/tempo/`) is the model; this change reuses its window, table, JSON and failure parts.  `profiling-senders` set the labels this change reads (`profiler`, `hostname`, the process names).  This design is the shared base; `profiling-reads`, `profiling-top`, `profiling-tree` and `profiling-diff` build on it and do not repeat it.

jfr-parser v0.18.0 (pinned by Pyroscope 2.3.1) writes these IDs (`name:sample_type:sample_unit:period_type:period_unit`): CPU `process_cpu:cpu:nanoseconds:cpu:nanoseconds`; wall `wall:wall:nanoseconds:wall:nanoseconds`; allocation `memory:alloc_in_new_tlab_bytes:bytes:space:bytes` and `memory:alloc_outside_tlab_bytes:bytes:space:bytes` (each with an `_objects` count sibling); monitor locks `mutex:delay:nanoseconds:mutex:count` and thread park `block:delay:nanoseconds:block:count` (each with a `contentions` count sibling).  eBPF writes the CPU ID only.  Pyroscope's distributor writes `service_name="unknown_service"` on a profile that has none.

## Goals / Non-Goals

Goals: the `profiling` group, `profiling services`, the port and adapter with the series read, the type map, the selector rendering, the shared output and backend-call parts, the help topic, and the Pyroscope limits the read path needs.
Non-goals: cross-cluster reads, an `export` command, sample volume in `services`, any retention or deletion.

## Decisions

**S1. The port is neutral.**  `target-api/services/ProfileQueryService.kt`:

- `series(criteria: ProfileCriteria.Filter, window: TimeWindow, timeout: Duration): Result<List<ProfileSeries>>`.  `ProfileSeries(service: String?, host: String?, profiler: Profiler?, kind: ProfileKind?, nativeType: String)`: one distinct label set.  `kind` is null for a type no kind maps; `profiler` is null when the set has no `profiler` label.
- `@JvmInline value class Profiler(val label: String)` with `EBPF` (`ebpf`) and `ASPROF` (`asprof`).  Any stored value is kept as written, so a value from another sender is not lost.  `Profiler.parseOption(text)` accepts only `ebpf` and `asprof` and fails with that list.
- `enum class ProfileKind(shortName, unit)`: `CPU("cpu", NANOSECONDS)`, `ALLOC("alloc", BYTES)`, `LOCK("lock", NANOSECONDS)`, `WALL("wall", NANOSECONDS)`.  `ProfileKind.parse(text)` fails on an unknown name with the valid list.
- `sealed interface ProfileCriteria`: `Filter(cluster, service: String?, host: String?, labels: Map<String, String>)` or `Native(selector)`.  `Native` is the user's raw selector, sent unchanged; the tenant header still applies and the cluster scope does not, as with `tracing search --query`.  The port does not name its language.
- Failures are `BackendReadException` (S6).  Only `java.time` and Kotlin types.

The port is in `target-api` because a later target can bring its own profile store.  The adapter is root `services/profilereads/pyroscope/PyroscopeProfileQueryService`, with `PyroscopeTypes`, `PyroscopeSelector` and the Connect response classes.  The read code lives in `services/profilereads/`, not `services/profiling/`, because the top-level `profiling/` package already holds async-profiler control.  *Alternative:* a port that takes a Pyroscope selector string.  Rejected: it puts the backend's language in the port.

**S2. The type map lives in the adapter.**  `PyroscopeTypes` maps each kind to the IDs above: `CPU` to the CPU ID; `ALLOC` to both TLAB byte IDs; `LOCK` to both delay IDs; `WALL` to the wall ID.  One kind is one unit, so its IDs add up.  The count siblings are not mapped: they are a second measure of the same events.  Every other ID maps to no kind and still reaches the port as `nativeType`.

**S3. Selector rendering, on the shared builder.**  Pyroscope parses `labelSelector` with Prometheus' parser (`pkg/model/labels.go:30`), so `PyroscopeSelector.render(filter, matchers)` is `PromSelector("", list).render()` on the existing `PromMatcher` (`services/PromQl.kt`), which quotes through `quoteLabelValue`.  The list is `cluster` first, then `service_name` and `hostname` when set, then `--label` keys in sorted order, then the extra matchers a read source adds (`profiling-reads`).  An alternation is `PromMatcher.re(label, PromQl.regexAlternation(values))`, which escapes RE2 metacharacters.  No second renderer and no second escaper.  `Native` is sent as typed.

**S4. The series read.**  One `POST /querier.v1.QuerierService/Series` (Connect, JSON) with `matchers: [selector]`, `labelNames: ["service_name", "hostname", "profiler", "__profile_type__"]`, `start` and `end` in epoch milliseconds (start rounded down, end up).  Pyroscope returns each distinct set of those labels once (`getSeriesLabels`), so the answer grows with services x hosts x profilers x types.  The work does not: `querySeriesLabels` walks every matching posting in every block of the window, and the cluster matcher does not prune v2 blocks (the metastore filters on dataset labels only), so a long window in a shared tenant scans every cluster's blocks.  QA measures it.  A missing label is absent from the set: `service` or `host` is then null.  The JSON parser reads 64-bit numbers as a number or a string, because proto3 JSON writes them as strings.

**S5. `profiling services`.**  `@RequireProfileSetup @RequiresProxy`, refused on a redirect cluster through `requireLocalTelemetryStack`.  Options: `--host`, the `TimeWindowOptions` mixin (default 1h), `--json`.  It has no `--limit`: it is a discovery list, and shows every row.

- One row per `service_name` value, printed as stored (`unknown_service` included, because it passes to `--service`), sorted by name.  `HOSTS` lists the hosts in natural order (`db2` before `db10`), at most 5, then `+N`; `-` when no set of the service has a host.  `PROFILERS` lists `asprof`, `ebpf`, then any other value as written, then `unknown` for sets with no `profiler` label.  `TYPES` lists the short names present, in the order `cpu,alloc,lock,wall`, so each passes to `--type`.
- A header line gives the window, `--host` when set, and the row count.
- `--json` prints `profiling.services.v1`: `schema`, `window`, and each service with `service`, every host, `profilers`, `types` (short names) and `nativeTypes` (every ID, mapped or not).  The text shows no unmapped ID, so every `TYPES` entry is a valid `--type`.
- No sample volume (the issue).

**S6. Shared output and one backend call, moved and not copied.**

- `TextTable`, `TerminalText`, `TimeOfDayText`, `WindowJson`, `durationMs` and the JSON encoder (renamed `readoutJson`) move from `commands/tracing/` to `commands/readout/`; the tracing imports change.
- `TraceSearchException` is renamed `BackendReadException` and moves to `target-api/services/BackendReadException.kt`, with the same four cases (`Unreachable`, `TimedOut`, `BackendError`, `BadResponse`).  Each case takes the backend and the `what` words, and Tempo passes `"search"`, so every tracing message stays as it is and no tracing assertion changes.
- `commands/readout/BackendFailureText.of(failure, window, zone, what, advice)` words the four cases; `TracingFailureText` keeps `SpanExemplarLookupFailed` and `SearchStepFailed` and calls it.
- `services/BackendCall`, beside `ObservabilityHttp`, is the one classification of a backend read.  `get` and `post(backend, port, path, body, timeout, request, errorMessage, parse)` return `Result<T>`.  A `SocketTimeoutException` or a 504 is `TimedOut`.  Another `InterruptedIOException` sets the interrupt flag again and propagates.  An `IOException` is `Unreachable`.  Another status is `BackendError` with the request and `errorMessage(body)` or the body's first line.  A 200 that `parse` refuses is `BadResponse`.  `classify(backend, throwable, request)` serves a caller that holds its own response.  Tempo moves onto `post`/`get`, and Mimir's `searchFailure` onto `classify`.  Pyroscope passes an `errorMessage` that reads Connect's `{"code","message"}`.

*Alternative:* a profiling copy of each part.  Rejected: two tables, two failure texts and three classifications drift (they already differ).

**S7. Empty results and the hint.**  `profiling services` with no row prints `No service sent profiles between <start> and <end>.` and the source text `ProfilingSourcesText`: eBPF profiles every process on every node (host processes by process name), Cassandra's async-profiler sends as `cassandra` only while `cassandra profile start` runs on the hosts it names, presto and trino send through the Java agent, and a managed OpenSearch domain sends none.  Exit 0.  The later commands' empty result prints one line naming the window and filters, then `See which services sent profiles: easy-db-lab profiling services`.  That text is `ProfilingEmptyHint`, built here and used by `top`, `tree` and `diff`.

**S8. Pyroscope limits.**  Pyroscope 2.3.1 refuses a query longer than `max_query_length` (24h default) and silently moves a start older than `max_query_lookback` (7d default) to that limit, so an old window reads as empty.  `config.yaml` sets both to `0` under `limits`.  Task 1.1 reads `/config` from the pinned container and lists every timeout on the query path; each is raised to 2m as Tempo's are.  `Constants.ProfilingQuery.READ_TIMEOUT` is 130 s, so Pyroscope's own error arrives first.

**S9. Help and docs.**  `help/profiling.md` (frontmatter `name: profiling`): recipe "which services send profiles" (this change); the later changes add theirs.  Every recipe line starts with `easy-db-lab `.  It explains the two profilers and that a host process is named by its process.  `observability.md` gets one line under "CLI access": `easy-db-lab profiling services`; see `help profiling`.

## Risks / Trade-offs

- The Connect JSON shapes are checked by the integration test against the pinned image, decoding the live answer with the production parser.
- A `Series` read over a long window costs an index scan of every block in it; QA records 1h and 7d, and the 100-host step (P4) records 24h and 7d.

## Test plan

Every Gradle tier runs on the EC2 build servers, never on the laptop.  CI runs both tiers.  Each control is done once by the builder: break the named code, see the test fail, revert, and record it in the PR.  Integration tests poll with `pollUntilOrThrow`; no fixed sleeps.

| Test | Tier | Control |
|---|---|---|
| `ProfileKindTest`: each short name parses; `CPU` is case-insensitive; an unknown name fails listing `cpu, alloc, lock, wall`; `Profiler.parseOption` takes `ebpf` and `asprof` only | unit | drop `wall` from the list |
| `PyroscopeTypesTest`: each kind's IDs as S2; a count sibling and an unknown ID map to no kind | unit | map the `_objects` sibling to `ALLOC` |
| `PyroscopeSelectorTest`: cluster always first; service, host and labels added when set; sorted keys; a quote and a backslash escaped; an alternation of `default/x.y` keeps its `.` literal; `Native` unchanged | unit | drop the cluster matcher; skip `regexAlternation` |
| `BackendCallTest` (on `RecordingObservabilityHttp`): a 504 and a `SocketTimeoutException` are `TimedOut`; another `InterruptedIOException` propagates with the flag set; a refused connection is `Unreachable`; a 400 is `BackendError` with `errorMessage`'s text, or the first line of a non-JSON 502; a 200 that `parse` refuses is `BadResponse` | unit | map 504 to `BackendError`; drop the re-interrupt |
| `PyroscopeProfileQueryServiceTest` (`RecordingObservabilityHttp`): port 4040; the Series path and body; start rounded down and end up, in ms; `labelNames`; the timeout passed through; string and number int64; a Connect `{"code","message"}` 400's message in the exception; a 504 with `{"code":"deadline_exceeded",…}` (the body task 1.1 records) is `TimedOut`; a `--host` filter renders `hostname="db1"` in the sent selector | unit | send seconds; read only numbers |
| `ProfilingServicesReportTest`: rows sorted by name with `unknown_service` as a plain row; natural host order; exactly 5 hosts print no `+0`, 6 print `+1`; no host is `-`; `PROFILERS` as `asprof,ebpf`, another value as written, `unknown` for an unlabelled set; types in kind order with no unmapped ID; 60 rows all printed | unit | sort hosts as text |
| `ProfilingServicesTest` (fake port, no Mockito `Result` stubs): the cluster is the state's label name; empty prints the window and the source text and exits 0; a backend error exits non-zero with the backend's message; JSON equals a golden file; on a redirect cluster it refuses and the fake records no call | unit | exit 0 on a backend error |
| `BackendFailureTextTest`: the four cases name the backend, the window and the status or cause; tracing's two extra cases word as before | unit | drop the window |
| `PyroscopeProfileQueryServiceIntegrationTest` (Pyroscope 2.3.1 + LocalStack, `ObservabilityBackends.startPyroscope`, a container-routed `ObservabilityHttp`).  The folded pusher takes explicit `from` and `until`.  Pushes: clusters A and B in tenant T, and tenant U, with and without `hostname` and `profiler`.  Each exclusion is asserted only after the excluded data is seen: B's sets through a `Native` read, U's through U's tenant, the early push through a window that holds it.  Then: only A's sets return; a set with no host has a null host and one with no `profiler` a null profiler; a window that ends before the pushes is empty; a 25h window is accepted; `/config` shows both limits at `0s` and each task 1.1 timeout at `2m` | integration | drop the tenant header; drop the cluster matcher; remove `max_query_length` (the 25h read fails); put one timeout in the wrong block |
| Same class, Java agent: one JVM runs the pinned agent with the tool's agent flags, except `itimer` for CPU (perf events are not in Docker, as `PyroscopeAgentReplayIntegrationTest` notes).  Its workload: one thread holds a monitor for 50 ms while another waits; one thread parks on a `ReentrantLock` held for 50 ms; a loop allocates small objects and 4 MiB arrays.  Poll until each ID S2 maps for `cpu`, `alloc` and `lock` is in the series | integration | drop the 4 MiB arrays (the outside-TLAB ID never arrives) |

## QA fixtures (defined once; every profiling change's QA uses them)

Each profiling change runs its own real-cluster QA on its own PR, before it is marked ready, on a fresh cluster built from these fixtures, and records its commands, output and cost rows in the PR.

- P1. The cluster: 3 db, 2 app, control, a running OpenSearch domain, tagged so the off-hours shutdown skips it, its db AMI baked with `profiling-senders`.
- P2. Workloads: Cassandra with the stress job (KeyValue, 15 min); `cassandra profile start -- -e cpu --alloc 512k --lock 10ms` on all db nodes for the first 10 minutes, then `cassandra profile start -- -e wall` for 5; then `cassandra profile start --hosts db0 -- -e cpu` alone for 10 minutes; the neo4j, sysbench, ClickHouse, Trino and Presto kits, each driven by its own load step.
- P3. Before any workload, right after `up`: one `profiling services` run.
- P4. The 100-host step, run once on the `profiling-top` PR and reused by `tree` and `diff`.  A QA script (curl to `/ingest` on the control node; kept in the PR, not shipped) writes folded profiles into the QA tenant, under `cluster="scale-sim"`, the label mix that P2 really sends (its `profiling services --json`) scaled to 100 hostnames: 1h at the real 15 s cadence, and a sparse 7d spread.  Read with `--query '{cluster="scale-sim"}'`.  For `services`, whole-cluster `top`, `tree` and a 1h `diff`, over 1h, 24h and 7d, record: wall time, response bytes, the `truncated` share, and Pyroscope's peak memory and CPU (`kubectl top pod` through the workspace wrapper, sampled during the read).  The PR states each number; no extrapolation.  What to do if a read runs the control node out of memory is a follow-up.
- Cost rows, common to every change: wall time and response bytes of each command; Pyroscope container memory and CPU before and during.

## QA for this change (on its PR)

Fixtures P1 to P3.  Pass when:

- P3 lists only `ebpf` services: Cassandra as `cassandra` on db0 to db2, host processes by process name, the system pods; the row count is in the PR.
- After P2: `cassandra` has exactly db0 to db2, `PROFILERS` `asprof,ebpf` and `cpu,alloc,lock,wall`; `presto` and `trino` have their app nodes as hosts and `asprof,ebpf`; neo4j, sysbench and ClickHouse each appear as their `<namespace>/<container>` eBPF service with `ebpf` and `cpu`; nothing names OpenSearch.  Each row is checked against the Grafana Pyroscope service list.
- `--host db0` lists `cassandra` with `asprof,ebpf`; `--host` with an app node that runs a Presto worker lists `presto` with `asprof`.
- `--json | jq` holds every host and `nativeTypes`; `--since 2d` and `--since 7d` succeed, with their times in the cost rows.
- Pyroscope scaled to 0 with the workspace `kubectl` wrapper: the command exits non-zero naming Pyroscope; scaled back, it succeeds.
