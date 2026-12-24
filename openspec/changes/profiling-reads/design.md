## Context

`profiling-services` built the port with `series`, the type map, the selector on `PromSelector`, `BackendCall` and the shared output.  `profiling-senders` made every profile carry `profiler` and `hostname`.  This change builds the read that `top`, `tree` and `diff` share: which profiler to read for each (service, host), and the merged call tree.  It adds no command; `profiling-top` is its first user and ships with it.

Pyroscope 2.3.1 serves, both as Connect JSON:

- `POST /querier.v1.QuerierService/SelectSeries`: `profileTypeID`, `labelSelector`, `start`, `end` (epoch ms), `groupBy`, `step` (seconds).  It emits a point only for a step that has data (`pkg/model/timeseriescompact/range.go`, `RangeSeries`).
- `POST /querier.v1.QuerierService/SelectMergeStacktraces`: `profileTypeID`, `labelSelector`, `start`, `end`, `maxNodes`.  The default format answers a `flamegraph`: `names`, `levels` (each a flat list of `[xOffsetDelta, total, self, nameIndex]` per node), `total`, `maxSelf` (`pkg/model/flamegraph.go`, `NewFlameGraph`).  Level 0 is the root, named `total`.  A node's absolute offset is its delta plus the end (offset + total) of the node before it on that level; its parent is the node one level up whose span holds it.  Pyroscope keeps the nodes above the cap's cut value and puts the rest of each node's children into one child named `other`; it also folds a real function named `other` into it, so `other` is a reserved name.  `maxNodes` defaults to 8,192 and may be at most 1,048,576.

## Goals / Non-Goals

Goals: the presence read, the profiler rule per (service, host), the read sources, `ProfileReader`, `mergedTree`, the decoder, the merge, the shared tree walk.
Non-goals: a command (`profiling-top`), line numbers, pprof output.

## Decisions

**E1. The port gains two reads.**  On `ProfileQueryService`:

- `presence(filter, kind, window, step, timeout): Result<List<ProfilePresence>>`.  `ProfilePresence(service: String?, host: String?, profiler: Profiler?, nativeType: String, stepsWithData: List<Instant>)`.  The adapter sends one `SelectSeries` per ID the kind maps, grouped by `service_name`, `hostname` and `profiler`, and keeps each point's time.  For `cpu` that is one read; for `alloc` and `lock`, two.
- `mergedTree(request: ProfileTreeRequest): Result<CallTree>`, `ProfileTreeRequest(criteria, kind, window, source: ProfileSource?, timeout)`.  The adapter reads one tree per ID: the source's `nativeTypes`, or every mapped ID when `source` is null (`--query`).  It merges them with `CallTrees.merge`.
- `CallTree(kind, total: Long, truncated: Long, roots: List<CallNode>)`; `CallNode(name, self: Long, total: Long, cut: Boolean, children: List<CallNode>)`.  A `cut` node stands where Pyroscope put the children it dropped, so the tree keeps where the lost value sits.  Neither is a data class, so no generated `equals` or `toString` recurses through a deep tree.  `truncated` is the sum of the `cut` nodes; `total` includes it.
- `ProfileSource(matchers: List<SourceMatcher>, nativeTypes: Set<String>)`: neutral label matchers (`Eq`, `In`, `NotIn` on `service_name`, `hostname` or `profiler`; an empty value matches an absent label).  The adapter renders them after the filter's matchers (services S3).

**E2. The profiler rule, per (service, host).**  `services/profilereads/ProfilerSelection.choose(presence, window, step, override): ProfilerChoice` (pure).  Owner decision: choose per (service, host), not per service.

- A *pair* is one (service, host) in the presence answer; a null host is its own pair.
- An `asprof` pair *covers the window* when the union of its IDs' `stepsWithData` holds every step of the window except, at most, the first and the last.  A window of fewer than three steps needs one step with data.
- The choice for a pair: `asprof` when it covers the window; else `ebpf` when the pair has `ebpf` data; else `asprof` when it has some; else the first other labelled value by name, as written; else unknown (no `profiler` label).
- A pair with `asprof` data that does not cover the window gets a note: `cassandra on db0: asprof covers 10m of 60m; ebpf used` (or `; no ebpf`).  Notes for one service with the same text are grouped, hosts listed at most `HOSTS_SHOWN` then `+N`.
- `--profiler ebpf|asprof` skips the rule: one source with that profiler, the other matchers from the filter.  The notes about partial `asprof` coverage still print.
- `--query` skips the presence read and the rule: one null source.
- Step: `max(window / COVERAGE_STEPS, COVERAGE_MIN_STEP)`, with `COVERAGE_STEPS = 60` and `COVERAGE_MIN_STEP = 2m`.  The reconcile uploads a chunk every 60 s, so a 2m step holds at least one chunk while a session runs.  Task 1.1 confirms which time Pyroscope gives an uploaded chunk, and the step follows from that.

This closes both ways that per-service selection lost data: a session on db0 only no longer hides db1 and db2's eBPF data, and a 10-minute session no longer makes a 60-minute read hold 10 minutes of Cassandra.

**E3. The read sources.**  `ProfilerChoice.sources()` turns the choices into few selectors, bounded by the services that are not read with `ebpf` rather than by the cluster size:

- For each non-`ebpf` profiler: its services grouped by the same host set, one source per group: `profiler="asprof"`, `service_name` in the group, `hostname` in the hosts.
- `ebpf`: one source `profiler="ebpf"` with `service_name` not in the services that have a non-`ebpf` pair, and one per group of those services with the same non-`ebpf` host set: `service_name` in the group, `hostname` not in those hosts.  An eBPF service that starts sending between the two reads is still read.
- Unknown: `profiler=""` and the pairs as positive lists.  It reads only data that older senders wrote.
- A list that is one value equal to the filter's `--service` or `--host` is left out, so one restriction has one owner (the filter).
- Each source's `nativeTypes` is the union of its pairs' IDs.  A source with none is not read, so `--type alloc` sends no eBPF read.

**E4. `ProfileReader` holds the read sequence.**  `services/profilereads/ProfileReader` (Koin, root, neutral):

- `read(criteria, kind, window, override): Result<ProfileRead>`.  `ProfileRead.Empty(choice)` when the presence answer is empty: no tree read is sent.  `ProfileRead.Tree(tree, choice)` otherwise: one `mergedTree` per source, merged with `CallTrees.merge`.  Under `--query` it reads the tree and reports `Empty` when its total is 0.
- `readPair(base, new): Result<ProfilePair>` for `diff`, with each side chosen on its own (`profiling-diff`).
- One deadline per command, `Constants.ProfilingQuery.READ_DEADLINE` (5 min), from an injected `Clock`: each read gets `min(READ_TIMEOUT, time left)`, and when none is left the read fails as `TimedOut`, naming it.  The reads run one after another; Pyroscope already runs each across up to 50 to 100 block reads, and parallel CLI reads would stack that memory.
- `ProfilerChoice.describe()` gives the header text: `profilers: asprof cassandra(db0), presto(app0,app1); ebpf for the rest`, then the notes.  The JSON carries every pair and its profiler.

*Alternative:* the sequence in a picocli mixin and each command (the first plan).  Rejected: a mixin is not a Koin component, three commands repeat the order, and every command test re-proves it.

**E5. The decoder and the merge.**  `services/profilereads/pyroscope/FlameGraphDecoder` (pure) turns the answer into a `CallTree`.  It decodes the offsets and matches each level to the one above with an in-order cursor (both are in offset order), so a zero-width node at a sibling's end still finds its parent.  It reads 64-bit values as a number or a string, and marks an `other` node with no children as `cut`.  A flame graph whose `total` is 0 is an empty `CallTree`.  A malformed answer (a name index out of range, a child with no parent) is `BackendReadException.BadResponse`.  `services/profilereads/CallTrees.merge` (pure) merges by path: each node's children are indexed by name in a hash map, built once per node, and `cut` nodes at one path merge into one.  The cap is `Constants.ProfilingQuery.MAX_NODES` (65,536), a constructor parameter so the integration test can force truncation; it is also the memory bound of one read (the answer is held as a `String`, then parsed).  *Alternatives:* pprof (needs a protobuf decoder, much larger) and the `tree` bytes format (undocumented).  Rejected.

**E6. One tree walk.**  `services/tracing/SpanTreeWalk` is generic already.  It moves to `services/trees/TreeWalk`, renamed, with its test; `sum` takes a `Long` weight, and the tracing callers pass their counts as `Long`.  The merge and every profile fold use it, so no profile tree is walked on the thread's call stack.

## Risks / Trade-offs

- A profile with more than 65,536 nodes above the cut loses detail to `truncated`; every header shows its share.  P4 measures it at 100 hosts.
- At a session's edge, a short window can flip between profilers from one run to the next; the note says why each time.

## Test plan

Every Gradle tier runs on the EC2 build servers, never on the laptop.  CI runs both tiers.  Each control is done once by the builder: break the named code, see the test fail, revert, and record it in the PR.  Integration tests poll with `pollUntilOrThrow`, and see the excluded data before they assert an exclusion.

| Test | Tier | Control |
|---|---|---|
| `ProfilerSelectionTest`: asprof covering the window and eBPF on one pair picks asprof; asprof on db0 only and eBPF on db0 to db2 picks asprof for db0 and eBPF for db1, db2; asprof for 10 of 60 steps picks eBPF with the note `covers 10m of 60m`; missing only the first and last step still covers; a middle gap does not; partial asprof with no eBPF reads asprof with `; no ebpf`; an unrecognised value is read as written; no label is unknown; a 2-step window; `--profiler` gives one source and keeps the notes | unit | choose per service (any host's asprof picks asprof); count coverage from the first to the last step only |
| `ProfilerChoiceSourcesTest`: the asprof group is a positive list; the eBPF source is the complement; two services with the same asprof hosts share one source; a single value equal to `--service` is left out; each source's `nativeTypes`; a source with none is dropped | unit | render the eBPF source as a positive list of every eBPF service |
| `ProfileReaderTest` (fake port): presence comes first and its sources reach `mergedTree`; an empty presence sends no tree read; `--query` sends no presence read; trees of two sources merge; the deadline shortens each later timeout and fails the read past it, naming the read; a failure on the second source fails the read | unit | read the tree when presence is empty |
| `FlameGraphDecoderTest`: a golden flamegraph JSON (saved by task 1.1) decodes to the pushed stacks and values; a hand-built answer with a second root and sibling offsets decodes each parent right; a zero-total node at a sibling's end finds its parent; int64 as strings; an `other` leaf is `cut` and counts in `truncated`; an `other` node with children is a plain function; total 0 is empty; a bad name index is `BadResponse` | unit | use the delta as the absolute offset |
| `CallTreesMergeTest`: two trees merge by path; values add; a path in one only is kept; two `cut` nodes at one path merge into one and `truncated` is their sum; a root with 10,000 children merged with itself gives 10,000 children of double value | unit | match children by position |
| `TreeWalkTest` (moved): the tracing cases, and `sum` over `Long` values above `Int.MAX_VALUE` | unit | sum as `Int` |
| `PyroscopeProfileQueryServiceTest` (`RecordingObservabilityHttp`): `presence` sends one `SelectSeries` per mapped ID with the `groupBy` and the step in seconds; `mergedTree` sends one request per ID in the source's `nativeTypes` and none for an ID outside it; each source's matchers after the filter's; body fields, `maxNodes` 65,536, ms window, the given timeout | unit | read every mapped ID |
| `PyroscopeProfileQueryServiceIntegrationTest`, read cases (Pyroscope 2.3.1, the folded pusher with explicit `from`/`until`).  Stacks `main;a;b 30`, `main;a;c 10`, `main;b 20`, `main;r;r;x 5` read through `ProfileReader` give the exact tree; another cluster's push (first seen through `--query`) is not in A's tree; an adapter with a cap of 4 reports `truncated > 0` with `total` unchanged | integration | ignore `truncated`; drop the cluster matcher |
| Same class, double count and partial coverage: `cassandra` on db0 from both profilers for the whole window (eBPF 100, asprof 70); `cassandra` on db1 eBPF only (40); `cassandra` on db2 eBPF (50) for the whole window and asprof (20) for its last fifth; `default/x.y` on app0 from both profilers for the whole window (eBPF 30, asprof 25); a decoy `default/xzy` on app0, eBPF only (9).  The whole-cluster CPU total is 70 + 40 + 50 + 25 + 9 = 194; the choice names db0 and app0 asprof, db1 and db2 eBPF, with db2's note; `--profiler ebpf` gives 229 | integration | render no `profiler` matcher (db0 and app0 count twice); skip `regexAlternation` (the eBPF complement `!~` then drops the decoy, 185) |
| Same class, labels: `presto` pushed with `component=worker` (11) and `component=coordinator` (7); `--label component=worker` reads 11 | integration | drop the `--label` matchers |

## QA for this change

It ships in the `profiling-top` PR and uses that QA: the per-host and partial-session cases there are this change's proof.
