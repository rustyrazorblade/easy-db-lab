## Context

`profiling-services` built the port with `series`, the type map, the selector on `PromSelector`, `BackendCall`, the read boundary (S10: only Pyroscope's query API) and the shared output.  `profiling-senders` made every profile carry `profiler` and `hostname`.  This change builds the read that `top`, `tree` and `diff` share: which profiler to read for each (service, host), and the merged call tree.  It adds no command; `profiling-top` is its first user and ships with it.

Pyroscope 2.3.1 serves, as Connect JSON:

- `POST /querier.v1.QuerierService/Series` (services S4): index-only, every distinct label set.
- `POST /querier.v1.QuerierService/SelectSeries`: `profileTypeID`, `labelSelector`, `start`, `end` (epoch ms), `groupBy`, `step` (seconds).  `RangeSeries` (`pkg/model/timeseriescompact/range.go:26,61`) walks steps from `start` and labels each point with the end of its step; it emits a point only for a step that has data.  The query reads the profile rows of the window (`pkg/querybackend/query_time_series.go:27-36`), so it costs about as much as a tree read.
- `POST /querier.v1.QuerierService/SelectMergeStacktraces`: `profileTypeID`, `labelSelector`, `start`, `end`, `maxNodes`.  The default format answers a `flamegraph`: `names`, `levels` (each a flat list of `[xOffsetDelta, total, self, nameIndex]` per node), `total`, `maxSelf` (`pkg/model/flamegraph.go`, `NewFlameGraph`).  Level 0 is the root, named `total`.  A node's absolute offset is its delta plus the end (offset + total) of the node before it on that level; its parent is the node one level up whose span holds it.  Pyroscope keeps the nodes above the cap's cut value and puts the rest of each node's children into one child named `other`; it also folds a real function named `other` into it, so `other` is a reserved name.  `maxNodes` defaults to 8,192 and may be at most 1,048,576.

The async-profiler cadence is the session's `--loop` (default `15s`, at least `ProfilingConstants.MIN_LOOP_SECONDS` = 10 s, any longer value).  `edl-profiling-reconcile` stamps each chunk `from = mtime - loop`, `until = mtime` (`:1175`), ships a chunk once it is older than one loop plus `SHIP_GRACE_SECONDS` (10 s), on a timer every `RECONCILE_INTERVAL_SECONDS` (60 s), at most 6 chunks a pass.  So asprof points are one loop apart, and the newest is up to two loops plus about 70 s behind `now`.

## Goals / Non-Goals

Goals: the pair read, the coverage read, the profiler rule per (service, host), the read sources, `ProfileReader`, `mergedTree`, the decoder, the merge, the shared tree walk and the shared read deadline.
Non-goals: a command (`profiling-top`), line numbers, pprof output, any read from the nodes (S10).

## Decisions

**E1. The port.**  On `ProfileQueryService`:

- `series` gains `kind: ProfileKind? = null`.  When set, the adapter adds `__profile_type__=~` the kind's IDs (`regexAlternation`), so the answer holds only that kind's label sets.  This index-only read gives every pair, its profilers, its IDs and the empty check.
- `coverage(filter, kind, pairs: Set<ProfilePair>, window, step, timeout): Result<List<ProfileCoverage>>`.  `ProfilePair(service: String?, host: String?)`; `ProfileCoverage(pair, points: List<Instant>)`.  The adapter sends one `SelectSeries` per kind ID that the pairs hold, with `profiler="asprof"`, `service_name` and `hostname` as positive lists of the pairs (a null host is the empty alternative), grouped by `service_name` and `hostname`.  It drops rows for pairs not in the set and unions each pair's points over the IDs.  Its size is the asprof pairs times the steps, whatever the eBPF fleet is.
- `mergedTree(request: ProfileTreeRequest): Result<CallTree>`, `ProfileTreeRequest(criteria, kind, window, source: ProfileSource?, timeout)`.  The adapter reads one tree per ID: the source's `nativeTypes`, or every mapped ID when `source` is null (`--query`).  It merges them with `CallTrees.merge`.
- `CallTree(kind, total: Long, truncated: Long, roots: List<CallNode>)`; `CallNode(name, self: Long, total: Long, cut: Boolean, children: List<CallNode>)`.  A `cut` node stands where Pyroscope put the children it dropped.  Neither is a data class, so no generated `equals` or `toString` recurses through a deep tree.  `truncated` is the sum of the `cut` nodes; `total` includes it.
- `ProfileSource(matchers: List<SourceMatcher>, nativeTypes: Set<String>)`.  `SourceMatcher(field: SourceField, negated: Boolean, values: List<String?>)`, `enum SourceField { SERVICE, HOST, PROFILER }`; a null value means the label is absent.  The port names no label and no matcher syntax: `PyroscopeSelector` maps the fields to `service_name`, `hostname`, `profiler`, one value to `=`/`!=`, several to `=~`/`!~` through `regexAlternation`, and null to `""`.  The matchers come after the filter's (services S3).

**E2. The profiler rule, per (service, host).**  `services/profilereads/ProfilerSelection.choose(series, coverage, window, step, override): ProfilerChoice` (pure).  Owner decision: choose per (service, host).

- A *pair* is one (service, host) in the series answer; a null host is its own pair.
- Coverage of an `asprof` pair comes from its own point spacing, so any `--loop` works.  Its points are the sorted coverage points.  Its spacing `s` is `max(step, median gap between consecutive points)`.  A gap is too long when it is longer than `2s`.  The gaps are: `start` to the first point minus one step (a point is labelled with its step's end), each gap between points, and the last point to `end` minus `UPLOAD_LAG`.  The pair *covers the window* when it has at least two points and no gap is too long.
- `UPLOAD_LAG = RECONCILE_INTERVAL_SECONDS + SHIP_GRACE_SECONDS + 50 s` = 2 min, in `Constants.ProfilingQuery`, derived from `ProfilingConstants`.  With `MIN_LOOP_SECONDS` the uploader keeps up (6 chunks a pass), so the lag does not grow.
- The covered time is the window minus every too-long gap.  The note reports it.
- The choice for a pair: `asprof` when it covers the window; else `ebpf` when the pair has `ebpf` data; else `asprof` when it has some; else the pair's other value as written, a missing label last.  A value that is neither `ebpf` nor `asprof` and a missing label are one branch: read as written, with no coverage rule.
- A pair with `asprof` data that does not cover the window gets a `CoverageNote(service, hosts, covered, window, read)`.  Notes with the same service, covered time and read profiler are one note with every host.
- `--profiler ebpf|asprof` skips the choice: one source with that profiler and the filter's matchers.  Its `nativeTypes` is the union of the series IDs with that profiler; an empty union is `ProfileRead.Empty`.  The coverage read still runs when an `asprof` pair exists, so the notes still print.
- `--query` skips the series read, the coverage read and the rule: one null source.
- Step: `max(window / COVERAGE_STEPS, COVERAGE_MIN_STEP)`, with `COVERAGE_STEPS = 60` and `COVERAGE_MIN_STEP = MIN_LOOP_SECONDS` (10 s).  A 1h window has a 60 s step: a 15 s loop fills each step, a `--loop 5m` session gives a point every fifth step and a spacing of 5 min.

A window shorter than two loops holds fewer than two points; it reads `ebpf` with the note, and `--profiler asprof` reads it.  This closes both ways that per-service selection lost data: a session on db0 only no longer hides db1 and db2's eBPF data, and a 10-minute session no longer makes a 60-minute read hold 10 minutes of Cassandra.

**E3. The read sources.**  `ProfilerChoice.sources()` turns the choices into few selectors, bounded by the services that are not read with `ebpf`:

- For each non-`ebpf` profiler value (asprof, another value, or absent): its pairs grouped by service and then by the same host set, one source per group: the profiler matcher, `service_name` in the group, `hostname` in the hosts.  Each source is then an exact product of its services and hosts, so no pair outside the group is read.
- `ebpf`: one source `profiler="ebpf"` with `service_name` not in the services that have a non-`ebpf` pair, and one per group of those services with the same non-`ebpf` host set: `service_name` in the group, `hostname` not in those hosts.  An eBPF service that starts sending between the two reads is still read.
- A list that is one value equal to the filter's `--service` or `--host` is left out, so one restriction has one owner (the filter).
- Each source's `nativeTypes` is the union of its pairs' IDs.  A source with none is not read, so `--type alloc` sends no eBPF read.

**E4. `ProfileReader` holds the read sequence.**  `services/profilereads/ProfileReader` (Koin, root, neutral):

- `read(criteria, kind, window, override): Result<ProfileRead>`: the series read; `ProfileRead.Empty(choice)` when it is empty, with no other read; the coverage read only when an `asprof` pair exists; the choice; one `mergedTree` per source, merged with `CallTrees.merge`, as `ProfileRead.Tree(tree, choice)`.  Under `--query` it reads the tree and reports `Empty` when its total is 0.
- `readPair(base, new): Result<ProfileSides>` for `diff`: the baseline's whole sequence first, then the new side's, each with its own window, criteria and series read, and each with its own deadline, so a long `diff` has the budget of two `top` reads.  `--profiler` reaches both.  An empty side sends no tree read for it.
- The deadline: `services/ReadDeadline(clock, budget)` with `timeoutFor(cap): Duration?` (null when none is left).  It is extracted from `DurationSortSearch`, which then uses it.  `ProfileReader` starts one with `Constants.ProfilingQuery.READ_DEADLINE` (5 min) per sequence; each read gets `timeoutFor(READ_TIMEOUT)`, and null fails the read as `TimedOut`, naming it.  The reads run one after another; Pyroscope already runs each across up to 50 to 100 block reads, and parallel CLI reads would stack that memory.
- Each read logs its name, wall time and response bytes at debug (`KotlinLogging`, the workspace `debug.log`, never stdout), so QA records the series, coverage and tree time as separate rows.
- `ProfilerChoice` is typed: the pairs and their profilers, and the `CoverageNote`s.  `commands/profiling/ProfilerChoiceText` words them: `profilers: asprof cassandra(db0), presto(app0,app1); ebpf for the rest`, and `cassandra on db0,db1: asprof covers 10m of 60m; ebpf used` (or `; no ebpf, asprof used`), hosts at most `HOSTS_SHOWN` then `+N`.  The JSON carries the typed fields.

*Alternative:* the sequence in a picocli mixin and each command.  Rejected: a mixin is not a Koin component, three commands repeat the order, and every command test re-proves it.

**E5. The decoder and the merge.**  `services/profilereads/pyroscope/FlameGraphDecoder` (pure) turns the answer into a `CallTree`.  It decodes the offsets and matches each level to the one above with an in-order cursor (both are in offset order), so a zero-width node at a sibling's end still finds its parent.  It reads 64-bit values as a number or a string, and marks an `other` node with no children as `cut`.  A flame graph whose `total` is 0 is an empty `CallTree`.  A malformed answer (a name index out of range, a child with no parent) is `BackendReadException.BadResponse`.  `services/profilereads/CallTrees.merge` (pure) merges by path: each node's children are indexed by name in a hash map, built once per node, and `cut` nodes at one path merge into one.  The cap is `Constants.ProfilingQuery.MAX_NODES` (65,536), a constructor parameter so the integration test can force truncation; it is also the memory bound of one tree read.  *Alternatives:* pprof (needs a protobuf decoder, much larger) and the `tree` bytes format (undocumented).  Rejected.

**E6. One tree walk.**  `services/tracing/SpanTreeWalk` is generic already.  It moves to `services/trees/TreeWalk`, renamed, with its test; `sum` takes a `Long` weight, and the tracing callers pass their counts as `Long`.  The merge and every profile fold use it, so no profile tree is walked on the thread's call stack.

## Risks / Trade-offs

- A profile with more than 65,536 nodes above the cut loses detail to `truncated`; every header shows its share.  P4 measures it at 100 hosts.
- The series read's answer grows with the label sets (about 6,000 at 100 hosts, labels only, under 1 MB).  P4 records it.
- At a session's edge, a short window can flip between profilers from one run to the next; the note says why each time.

## Test plan

Every Gradle tier runs on the EC2 build servers, never on the laptop.  CI runs both tiers.  Each control is done once by the builder: break the named code, see the test fail, revert, and record it in the PR.  Integration tests poll with `pollUntilOrThrow`, and see the excluded data before they assert an exclusion.

| Test | Tier | Control |
|---|---|---|
| `ProfilerSelectionTest`, choice: asprof covering and eBPF on one pair picks asprof; asprof on db0 only and eBPF on db0 to db2 picks asprof for db0, eBPF for db1 and db2; partial asprof with no eBPF reads asprof with its note; another value and a missing label are each read as written | unit | choose per service (any host's asprof picks asprof) |
| `ProfilerSelectionTest`, coverage on a 1h window (60 s step): 15 s cadence over the window covers; points every 5 min (`--loop 5m`) cover; 15 s cadence that stops 4 min before `end` covers, 5 min before does not; a 20 min gap in the middle does not, and the note says `covers 40m of 60m`; one point does not; points missing only the first and last minute cover | unit | count a pair as covering when it has any point; use `step` as the spacing (the 5 min case fails) |
| `ProfilerSelectionTest`, step: 5m gives 10 s, 1h 60 s, 6h 6m, 24h 24m | unit | drop `COVERAGE_MIN_STEP` |
| `ProfilerSelectionTest`, override: `--profiler ebpf` gives one source and keeps the notes; `--profiler asprof` when the series hold only eBPF is `Empty` and sends no tree read | unit | read every mapped ID under the override |
| `ProfilerChoiceSourcesTest`: the asprof group is a positive list; the eBPF source is the complement; two services with the same asprof hosts share one source; a missing-label pair (a, h1) beside an eBPF and missing-label pair (a, h2) gives a source with h1 only; a single value equal to `--service` is left out; each source's `nativeTypes`; a source with none is dropped | unit | render the eBPF source as a positive list of every eBPF service; one host list across services |
| `ProfilerChoiceTextTest`: 7 hosts with one note print one line with 5 hosts and `+2`; two notes print two lines; the `asprof cassandra(db0), presto(app0,app1); ebpf for the rest` form | unit | one note line per host |
| `ProfileReaderTest` (fake port, injected clock): the series read comes first and its pairs reach the rule; no coverage read when no pair is `asprof`; an empty series sends no other read; `--query` sends no series read, and a tree total of 0 is `Empty`; trees of two sources merge; a slow read shortens the next timeout and a read past the deadline fails naming it; a failure on the second source fails the read | unit | read the tree when the series are empty; send the coverage read with no `asprof` pair |
| `ProfileReaderTest`, `readPair`: each side's series and coverage reads carry its own window and criteria; the baseline is read first; a base side whose series differ gets its own sources; each side has its own deadline (a slow baseline does not shorten the new side); an empty baseline sends no tree read for it; `--profiler asprof` reaches both | unit | build the baseline sources from the new side's series |
| `ReadDeadlineTest`: time left, zero and negative left are null, the cap wins when smaller; `DurationSortSearchTest` passes unchanged | unit | return a zero duration instead of null |
| `FlameGraphDecoderTest`: a golden flamegraph JSON (saved by task 1.1) decodes to the pushed stacks and values; a second root and sibling offsets decode each parent right; a zero-total node at a sibling's end finds its parent; int64 as strings; an `other` leaf is `cut` and counts in `truncated`; an `other` node with children is a plain function; total 0 is empty; a bad name index is `BadResponse` | unit | use the delta as the absolute offset |
| `CallTreesMergeTest`: merge by path; values add; a path in one only is kept; two `cut` nodes at one path merge and `truncated` is their sum; a root with 10,000 children merged with itself gives 10,000 children of double value | unit | match children by position |
| `TreeWalkTest` (moved): the tracing cases, and `sum` over `Long` values above `Int.MAX_VALUE` | unit | sum as `Int` |
| `PyroscopeProfileQueryServiceTest` (`RecordingObservabilityHttp`): `series` with a kind adds the type matcher; `coverage` sends one `SelectSeries` per held ID with `profiler="asprof"`, the pair lists, the `groupBy` and the step in seconds, and drops rows outside the pairs; a null host renders as the empty alternative; `mergedTree` sends one request per ID in `nativeTypes`; source matchers after the filter's; `maxNodes` 65,536, ms window, the given timeout | unit | send the coverage read with no `profiler` matcher |

The integration cases (Pyroscope 2.3.1 and the folded pusher with explicit `from`/`until`) are in `PyroscopeProfileQueryServiceIntegrationTest` and read through `ProfileReader`:

- Tree: stacks `main;a;b 30`, `main;a;c 10`, `main;b 20`, `main;r;r;x 5` give the exact tree; another cluster's push (first seen through `--query`) is not in A's tree; an adapter with a cap of 4 reports `truncated > 0` with `total` unchanged.  Controls: ignore `truncated`; drop the cluster matcher.
- Coverage and double count.  Window `[T0, T0+20m]`, step 20 s.  "Every push" is 20 pushes at `T0 + 30s + k·60s`, k = 0 to 19, each with `until` 60 s after `from`.  The expected point times come from task 1.1, not from the plan.  Pushes (value per push × count): `cassandra` db0 eBPF 5×20 and asprof 3×20; db1 eBPF 2×20; db2 eBPF 3×20 and asprof 5×4 (k = 16 to 19); db3 eBPF 4×20 and asprof 1×18 (k = 1 to 18); `default/x.y` on app0 eBPF 2×20 and asprof 1×20; the decoy `default/xzy` on app0 eBPF 1×20; `cassandra` on db4 with no `profiler` label, one push of 8; `trino` with no `profiler` and no `hostname`, one push of 4.  The whole-cluster CPU total is 60 + 40 + 60 + 18 + 20 + 20 + 8 + 4 = 230.  The choice names db0, db3 and app0 `asprof`, db1 and db2 `ebpf` with db2's note, db4 and the hostless `trino` as written.  `--profiler ebpf` gives 100 + 40 + 60 + 80 + 40 + 20 = 340.  Controls: any point covers (db2 reads asprof: 190); render no `profiler` matcher (db0, db3 and app0 count twice); skip `regexAlternation` (the complement drops the decoy: 210); read a missing label as `ebpf` (db4 and `trino` are lost: 218).
- Labels: `presto` pushed with `component=worker` (11) and `component=coordinator` (7); `--label component=worker` reads 11.  Control: drop the `--label` matchers.

## QA for this change

It ships in the `profiling-top` PR and uses that QA: the per-host, partial-session, `--loop` and 100-host cases there are this change's proof.
