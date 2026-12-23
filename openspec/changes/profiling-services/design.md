## Context

Pyroscope `grafana/pyroscope:2.3.1` runs on the control node, port 4040 (`Constants.K8s.PYROSCOPE_PORT`), with `multitenancy_enabled: true`, so every read carries `X-Scope-OrgID`.  Clusters in one tenant share its store.  `ObservabilityHttp` already sends each request to the control node's private address with the tenant header, through the per-client SOCKS route.  The tracing group (`commands/tracing/`, `TraceQueryService` in `target-api`, its Tempo adapter in `services/tracing/tempo/`) is the model; this change reuses its window, table, JSON and failure parts.  This design is the shared base; `profiling-top`, `profiling-tree` and `profiling-diff` build on it and do not repeat it.

What sends profiles today, checked against the sender source and our configuration (S0 changes the labels):

| Sender | Where | `service_name` | Other labels | Type IDs |
|---|---|---|---|---|
| Alloy 1.20.0 `pyroscope.ebpf` (`config.alloy`), every node | every process | pod: `<namespace>/<container>`; host process: `unspecified` (Alloy's `inferServiceName`) | `hostname`, `cluster`; pods add `namespace`, `pod`, `container` | `process_cpu:cpu:nanoseconds:cpu:nanoseconds` |
| `edl-profiling-reconcile` (Cassandra, async-profiler JFR), only while `cassandra profile start` runs | db nodes | `cassandra` (from `name=cassandra{...}`) | `hostname`, `cluster` | what the session samples (jfr-parser v0.18.0, below) |
| Pyroscope Java agent (`edl_patch_pyroscope`), presto and trino only | coordinator and worker pods | `presto` / `trino` | `cluster`, `component`; no `hostname` | cpu, alloc, lock (below) |

neo4j, sysbench and ClickHouse send no profile of their own: only eBPF profiles their pods.  A managed OpenSearch domain is outside the cluster and sends none.  Pyroscope's distributor writes `service_name="unknown_service"` on a profile that has none.  So today a merge of every service counts Cassandra twice (eBPF as `unspecified`, async-profiler as `cassandra`) and Presto and Trino twice (eBPF as `default/<container>`, the agent as `presto` / `trino`).

jfr-parser v0.18.0 (pinned by Pyroscope 2.3.1) writes these IDs (`name:sample_type:sample_unit:period_type:period_unit`): CPU `process_cpu:cpu:nanoseconds:cpu:nanoseconds`; wall `wall:wall:nanoseconds:wall:nanoseconds`; allocation `memory:alloc_in_new_tlab_bytes:bytes:space:bytes` and `memory:alloc_outside_tlab_bytes:bytes:space:bytes` (each with an `_objects` count sibling); monitor locks `mutex:delay:nanoseconds:mutex:count` and thread park `block:delay:nanoseconds:block:count` (each with a `contentions` count sibling).

## Goals / Non-Goals

Goals: the sender labels (S0), the `profiling` group, `profiling services`, the port and adapter with the series read, the type map, the selector rendering, the profiler selection rule, the shared output parts, the help topic, and the Pyroscope limits the read path needs.
Non-goals: cross-cluster reads, an `export` command, sample volume in `services`, any retention or deletion.

## Decisions

**S0. Sender labels (owner decision).**  Every profile carries `profiler` (`ebpf` or `async`), every host-bound profile carries `hostname`, and a process profiled by both carries one `service_name` from both:

- `config.alloy`, `ebpf_targets`: add `profiler="ebpf"`.  Name a host process from Alloy's `discovery.process` labels, which 1.20.0 sets by default (`__meta_process_exe`, `__meta_process_commandline`; checked in `discovery/process/args.go` and `discover.go`).  Each rule reads `service_name` and the process label joined with `;`, and its regex starts with `;`, so it matches only when no pod join already named the process (Alloy's relabel regexes are anchored).  First rule: a commandline holding `org.apache.cassandra.service.CassandraDaemon` gives `cassandra`, because the exe of every JVM is `java`.  Second rule: the exe's base name (`clickhouse-server`, `sshd`).  Fallback: a process with no readable exe keeps no `service_name`, and Alloy names it `unspecified` as today.
- `config.alloy`, `kubernetes_pods`: a pod label `easydblab/profile-service` replaces the `<namespace>/<container>` name, so the eBPF profile of a Java-agent pod has the agent's service name.
- `edl_patch_pyroscope`: the patch adds the pod label `easydblab/profile-service=<app>`, an env `EDL_NODE_NAME` from `spec.nodeName` listed before `JAVA_TOOL_OPTIONS`, and `hostname=$(EDL_NODE_NAME),profiler=async` in `-Dpyroscope.labels`.  Kubernetes expands `$(EDL_NODE_NAME)` because it is defined earlier in the same list.  The node name is the value Alloy's `hostname` already carries.
- `edl-profiling-reconcile`: `cassandra{hostname=…,cluster=…,profiler=async}`.  It is baked into the db AMI, so this change needs a bake (`requires-ami-bake`).

A profile with no `profiler` label (only an earlier sender's) reads as profiler unknown (S10).

**S1. The port is neutral.**  `target-api/services/ProfileQueryService.kt`:

- `series(criteria: ProfileCriteria.Filter, window: TimeWindow): Result<List<ProfileSeries>>`.  `ProfileSeries(service: String?, host: String?, profiler: Profiler?, kind: ProfileKind?, nativeType: String)`: one distinct label set.  `kind` is null for a type no kind maps; `profiler` is null when the set has no `profiler` label.
- `enum class Profiler(label)`: `EBPF("ebpf")`, `ASYNC("async")`, with `parse`.
- `ProfileSource(services: Set<String>?, profiler: Profiler?)`: one slice of a read, built by S10.  `services` null means every service; `profiler` null means no profiler matcher.
- `enum class ProfileKind(shortName, unit)`: `CPU("cpu", NANOSECONDS)`, `ALLOC("alloc", BYTES)`, `LOCK("lock", NANOSECONDS)`, `WALL("wall", NANOSECONDS)`.  `ProfileKind.parse(text)` fails on an unknown name with the valid list.
- `sealed interface ProfileCriteria`: `Filter(cluster, service: String?, host: String?, labels: Map<String, String>)` or `Native(selector)`.  `Native` is the user's raw selector, sent unchanged; the tenant header still applies and the cluster scope does not, as with `tracing search --query`.  The port does not name its language.
- Failures are `BackendReadException` (S6).  Only `java.time` and Kotlin types.

The port is in `target-api` because a later target can bring its own profile store.  The adapter is root `services/profiling/pyroscope/PyroscopeProfileQueryService`, with `PyroscopeTypes`, `PyroscopeSelector` and the Connect response classes.  *Alternative:* a port that takes a Pyroscope selector string.  Rejected: it puts the backend's language in the port.

**S2. The type map lives in the adapter.**  `PyroscopeTypes` maps each kind to the IDs above: `CPU` to the CPU ID; `ALLOC` to both TLAB byte IDs; `LOCK` to both delay IDs; `WALL` to the wall ID.  One kind is one unit, so its IDs add up.  The count siblings are not mapped: they are a second measure of the same events.  Every other ID maps to no kind and still reaches the port as `nativeType`.

**S3. Selector rendering.**  `PyroscopeSelector.render(filter, source)` gives `{cluster="<c>"[,service_name="<s>"][,hostname="<h>"][,<k>="<v>"]...[,service_name=~"<a>|<b>"][,profiler="<p>"]}`, every value through the shared `quoteLabelValue` (`target-api/configuration/QueryQuoting.kt`), each service in the alternation through `RegexQuote` (RE2 metacharacters escaped), labels in sorted key order so the request is stable.  A `source` with one service renders `service_name="<s>"`.  `Native` is sent as typed.

**S4. The series read.**  One `POST /querier.v1.QuerierService/Series` (Connect, JSON) with `matchers: [selector]`, `labelNames: ["service_name", "hostname", "profiler", "__profile_type__"]`, `start` and `end` in epoch milliseconds (start rounded down, end up).  Pyroscope returns each distinct set of those labels once (`getSeriesLabels`), so the answer grows with services x hosts x profilers x types, not with series.  A missing label is absent from the set: `service` or `host` is then null.  The JSON parser reads 64-bit numbers as a number or a string, because proto3 JSON writes them as strings.  An error answer is Connect's `{"code","message"}`; the adapter puts `message` in the exception, or the body's first line when it is not that shape.

**S5. `profiling services`.**  `@RequireProfileSetup @RequiresProxy`, refused on a redirect cluster through `requireLocalTelemetryStack`.  Options: `--host`, the `TimeWindowOptions` mixin (default 1h), `--limit`/`-n` (default 20), `--json`.

- One row per `service_name` value, printed as stored (`unspecified` and `unknown_service` included, because each passes to `--service`), sorted by name.  Pyroscope always stores a `service_name`, so there is no row for a missing one.  `HOSTS` lists the hosts in natural order (`db2` before `db10`), at most 5, then `+N`; `-` when no set of the service has a host.  `PROFILERS` lists `async`, `ebpf` in that order, and `unknown` for sets with no `profiler` label.  `TYPES` lists the short names present, in the order `cpu,alloc,lock,wall`, so each passes to `--type`.
- A header line gives the window and `--host` when set.  More services than `--limit` adds `… N more services; raise --limit`.
- `--json` prints `profiling.services.v1`: `schema`, `window`, and each service with `service`, every host, `profilers`, `types` (short names) and `nativeTypes` (every ID, mapped or not).  The text shows no unmapped ID, so every `TYPES` entry is a valid `--type`.
- No sample volume (the issue).

**S6. Shared output, moved and not copied.**  `TextTable`, `TerminalText`, `TimeOfDayText`, `WindowJson`, `durationMs` and the JSON encoder (renamed `readoutJson`) move from `commands/tracing/` to `commands/readout/`.  `TraceSearchException` is renamed `BackendReadException` and moves to `target-api/services/BackendReadException.kt`, with the same four cases and neutral message words ("read").  `TracingFailureText` splits: `commands/readout/BackendFailureText.of(failure, window, zone, what, advice)` words the four cases; `TracingFailureText` keeps `SpanExemplarLookupFailed` and `SearchStepFailed` and calls it.  `profiling services` passes `what = "series read"`.  *Alternative:* a profiling copy of each part.  Rejected: two tables and two failure texts drift.

**S7. Empty results and the hint.**  `profiling services` with no row prints `No service sent profiles between <start> and <end>.` and the source text `ProfilingSourcesText`: eBPF profiles every process on every node (host processes by process name), Cassandra's async-profiler sends as `cassandra` only while `cassandra profile start` runs, presto and trino send through the Java agent, and a managed OpenSearch domain sends none.  Exit 0.  The later commands' empty result prints one line naming the window and filters, then `See which services sent profiles: easy-db-lab profiling services`.  That text is `ProfilingEmptyHint`, built here and used by `top`, `tree` and `diff`.

**S8. Pyroscope limits.**  Pyroscope 2.3.1 refuses a query longer than `max_query_length` (24h default) and silently moves a start older than `max_query_lookback` (7d default) to that limit, so an old window reads as empty.  `config.yaml` sets both to `0` under `limits`.  Task 1.1 reads `/config` from the pinned container and lists every timeout on the query path; each is raised to 2m as Tempo's are, and the adapter's reads wait `Constants.ProfilingQuery.READ_TIMEOUT` (130 s), so Pyroscope's own error arrives first.

**S9. Help and docs.**  `help/profiling.md` (frontmatter `name: profiling`): recipes "which services send profiles" (this change); the later changes add theirs.  Every recipe line starts with `easy-db-lab `.  It explains the two profilers and the S10 rule, and that a host process is named by its process.  `observability.md` gets one line under "CLI access": `easy-db-lab profiling services`; see `help profiling`.  `docs/user-guide/profiling.md` and the `observability-stack` skill list the S0 labels.

**S10. One profiler per service (owner decision).**  A merge of both profilers' data for one process counts its time twice, so `top`, `tree` and `diff` read one profiler per service.  `services/profiling/ProfilerSelection` (root, neutral, pure) is the shared query builder's rule:

- Input: the `series()` answer for the read's filter and window, the kind, and `--profiler` when given.
- For each service: `async` when it has an `async` set of the kind in the window, else `ebpf` when it has an `ebpf` set, else unknown (sets with no `profiler` label).  Of the kind, so a Cassandra session that sampled only `wall` does not hide its eBPF `cpu`.
- Output: `ProfilerChoice(perService: Map<String, Profiler?>, sources: List<ProfileSource>)`, the services grouped by chosen profiler, one source per group (at most three).  The adapter reads each source per type ID and merges the trees.
- `--profiler ebpf|async` skips the rule: one source, every service, that profiler.  `--profiler` with `--query` fails: the user's selector is sent as typed, so the header says `profiler: as in --query`.
- `ProfilerChoice.describe()` gives the header text, `profilers: cassandra=async, presto=async, clickhouse-server=ebpf`, at most 8 services then `+N`; the JSON carries the whole map.

The rule needs the `series()` read before the tree read: one cheap index read (S4) per command.

## Owner questions

- Q1, Q2, Q3 of the first plan are answered by S0 and S10.  `--label` examples use labels the senders set: `component=worker` (the Java agent), `namespace=default` (eBPF pods).
- Q4.  Presto and Trino would still be counted twice after S10 if eBPF named their pods `default/<container>`; the `easydblab/profile-service` pod label in S0 is how this plan makes both profilers name them `presto` / `trino`.  It is not in the owner's list; say if it should go.

## Risks / Trade-offs

- The Connect JSON shapes are checked by the integration test against the pinned image, decoding the live answer with the production parser.
- A `Series` read over many blocks costs Pyroscope an index scan; the 1h default keeps it small, and QA records its time and bytes.

## Test plan

Every Gradle tier runs on the EC2 build servers, never on the laptop.  CI runs both tiers.  Each control is done once by the builder: break the named code, see the test fail, revert, and record it in the PR.  Integration tests poll with `pollUntilOrThrow`; no fixed sleeps.

| Test | Tier | Control |
|---|---|---|
| `ProfileKindTest`: each short name parses; `CPU` is case-insensitive; an unknown name fails listing `cpu, alloc, lock, wall` | unit | drop `wall` from the list |
| `PyroscopeTypesTest`: each kind's IDs as S2; a count sibling and an unknown ID map to no kind | unit | map the `_objects` sibling to `ALLOC` |
| `PyroscopeSelectorTest`: cluster always first; service, host and labels added when set; sorted keys; a quote and a backslash escaped; a source of two services renders an escaped alternation (`default/x.y` keeps its `.` literal); a source's profiler added; `Native` unchanged | unit | drop the cluster matcher; skip `RegexQuote` |
| `ProfilerSelectionTest`: a service with async and eBPF `cpu` picks async; with async `wall` only and eBPF `cpu`, `--type cpu` picks eBPF; eBPF only picks eBPF; neither picks unknown; services group into at most three sources; `--profiler ebpf` gives one eBPF source; `--profiler` with `--query` fails; `describe()` caps at 8 then `+N` | unit | pick async when the service has async of any kind |
| `AlloyProcessNamesIntegrationTest` (Alloy 1.20.0 container): the S0 naming rules live in `process-names.alloy`, a `declare` module that `config.alloy` imports with `import.file`; the test loads the same file with static targets and reads the output through Alloy's component API.  A CassandraDaemon commandline gives `cassandra`; exe `/usr/bin/clickhouse-server` gives `clickhouse-server`; no exe keeps no `service_name`; a pod-named target keeps its name; every target gets `profiler="ebpf"` | integration | drop the `;` guard, so the pod target is renamed |
| `kit-lib.test.sh` (the root script tests): the patch holds the `easydblab/profile-service` pod label, `EDL_NODE_NAME` before `JAVA_TOOL_OPTIONS`, and `hostname=$(EDL_NODE_NAME),profiler=async` in the labels | shell | list `JAVA_TOOL_OPTIONS` first |
| `edl-profiling-reconcile.test.sh`: the ingest name carries `profiler=async` | shell | drop the label |
| `PyroscopeProfileQueryServiceTest` (on `RecordingObservabilityHttp`): port 4040; the Series path and body; start rounded down and end up, in ms; `labelNames`; the 130 s timeout; string and number int64; a Connect error's `message` in the exception; a non-JSON 502's first line; a refused connection is `Unreachable` | unit | send seconds; read only numbers |
| `ProfilingServicesReportTest`: rows sorted by name with `unspecified` as a plain row; natural host order; 5 hosts then `+N`; no host is `-`; `PROFILERS` as `async,ebpf` and `unknown` for an unlabelled set; types in kind order with no unmapped ID; `--limit` footer | unit | sort hosts as text |
| `ProfilingServicesTest` (fake port, no Mockito `Result` stubs): `--host` reaches the criteria; the cluster is the state's label name; empty prints the window and the source text and exits 0; a backend error exits non-zero with the backend's message; JSON equals a golden file; redirect refused; `--limit 0` refused | unit | exit 0 on a backend error |
| `BackendFailureTextTest`: the four cases name the backend, the window and the status or cause; tracing's two extra cases still word as before | unit | drop the window |
| Pyroscope config test: `max_query_length` and `max_query_lookback` are `0`; each timeout task 1.1 lists is `2m` | unit | remove one key |
| `PyroscopeProfileQueryServiceIntegrationTest` (Pyroscope 2.3.1 + LocalStack, `ObservabilityBackends.startPyroscope`, a container-routed `ObservabilityHttp`): folded profiles pushed through `/ingest` for clusters A and B in tenant T and for tenant U, with and without `hostname` and `profiler`; one JVM running the pinned Java agent (as `PyroscopeAgentReplayIntegrationTest` starts it) with the tool's agent flags.  Asserts: only A's sets return; a set with no host has a null host and one with no `profiler` a null profiler; the agent's IDs include every ID S2 maps for `cpu`, `alloc` and `lock`; a window that ends before the pushes is empty; a 25h window is accepted; `/config` shows both limits at `0s` | integration | drop the tenant header; drop the cluster matcher; remove `max_query_length` (the 25h read fails) |

## QA fixtures (defined once; every profiling change's QA uses them)

Each profiling change runs its own real-cluster QA on its own PR, before it is marked ready, on a fresh cluster built from these fixtures, and records its commands, output and cost rows in the PR.

- P1. The cluster: 3 db, 2 app, control, a running OpenSearch domain, tagged so the off-hours shutdown skips it.
- P2. Workloads: Cassandra with the stress job (KeyValue, 15 min); `cassandra profile start -- -e cpu --alloc 512k --lock 10ms` on all db nodes for the first 10 minutes, then `cassandra profile start -- -e wall` for 5; the neo4j, sysbench, ClickHouse, Trino and Presto kits, each driven by its own load step.
- P3. Before any workload, right after `up`: one `profiling services` run.
- Cost rows, common to every change: wall time and response bytes of each command; Pyroscope container memory and CPU before and during; one line that extrapolates the bytes read to 100 nodes.

## QA for this change (on its PR)

Fixtures P1 to P3.  Pass when:

- The cluster's db AMI is baked from this branch (S0).
- P3 lists only `ebpf` services: Cassandra as `cassandra` on db0 to db2, host processes by process name, the system pods; `unspecified` only for processes with no readable exe.
- After P2: `cassandra` has db0 to db2, `PROFILERS` `async,ebpf` and `cpu,alloc,lock,wall`; `presto` and `trino` have their app nodes as hosts and `async,ebpf`; neo4j, sysbench and ClickHouse each appear as their `<namespace>/<container>` eBPF service with `ebpf` and `cpu`; nothing names OpenSearch.  Each row is checked against the Grafana Pyroscope service list.
- `--host` with an app node that runs a Presto worker lists `presto` with `async`, so the agent's `hostname` arrived;
- `--host db1` lists only services with db1; `--json | jq` holds every host and `nativeTypes`; `--since 2d` succeeds.
- Pyroscope scaled to 0 with the workspace `kubectl` wrapper: the command exits non-zero naming Pyroscope; scaled back, it succeeds.
