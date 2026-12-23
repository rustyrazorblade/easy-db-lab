## Context

`profiling-services` built the port, the type map, the selector, the shared output and the empty hint; this design uses them and does not repeat them.  Pyroscope 2.3.1 serves `POST /querier.v1.QuerierService/SelectMergeStacktraces` (Connect, JSON): `profileTypeID`, `labelSelector`, `start`, `end` (epoch ms), `maxNodes`, `format`.  The default format answers a `flamegraph`: `names`, `levels` (each a flat list of `[xOffsetDelta, total, self, nameIndex]` per node), `total`, `maxSelf` (`pkg/model/flamegraph.go`, `NewFlameGraph`).  Level 0 is the root, named `total`.  Offsets are delta-encoded per level: a node's absolute offset is its delta plus the end (offset + total) of the node before it on that level.  A node's parent is the node one level up whose `[offset, offset + total)` holds the child's offset.  Pyroscope keeps the nodes whose total is above the cap's cut value and puts the rest of each node's children into one child named `other`.  `maxNodes` defaults to 8,192 and may be at most 1,048,576 (`max_flamegraph_nodes_max`).

## Goals / Non-Goals

Goals: `profiling top`, the filter mixin, `mergedTree`, the decoder, `FunctionShares`.
Non-goals: line numbers or source files (the flame graph holds function names only), pprof output, any `export`.

## Decisions

**T1. The port gains `mergedTree`.**  `mergedTree(request: ProfileTreeRequest): Result<CallTree>`, with `ProfileTreeRequest(criteria: ProfileCriteria, kind: ProfileKind, window: TimeWindow, sources: List<ProfileSource>)`; `sources` comes from `ProfilerSelection` (services S10), and is one source with no matcher for `Native`.  `CallTree(kind, total: Long, truncated: Long, roots: List<CallNode>)`; `CallNode(name, self: Long, total: Long, cut: Boolean, children: List<CallNode>)`; a `cut` node stands where Pyroscope put the children it dropped (its `other` node), so the tree keeps where the lost value sits.  Neither is a data class, so no generated `equals` or `toString` recurses through a 100-frame tree.  `truncated` is the sum of the `cut` nodes; `total` includes it, so every share is of the whole profile.

**T2. The adapter reads one tree per source and type ID.**  For each source and each ID `PyroscopeTypes` maps to the kind, one request (selector from `PyroscopeSelector.render(filter, source)`) with `maxNodes = Constants.ProfilingQuery.MAX_NODES` (65,536), one after the other.  The cap is a constructor parameter, so the integration test can force truncation.  65,536 keeps a deep Java tree whole in practice and the answer to a few MB; the server default (8,192) folds most of such a tree into `other`.  `FlameGraphDecoder` (pure) turns the answer into a `CallTree`: it decodes the offsets, matches each level to the one above in one pass (both are in offset order), reads 64-bit values as a number or a string, and marks an `other` node with no children as `cut`.  Two trees of one kind merge by path (`CallTrees.merge`, pure: children matched by name, values added).  A flame graph whose `total` is 0 is an empty `CallTree`.  A malformed answer (a name index out of range, a child with no parent) is `BackendReadException.BadResponse`.  *Alternative:* the pprof format, which is never truncated.  Rejected: it needs a protobuf decoder and is much larger.  *Alternative:* Pyroscope's `tree` bytes format.  Rejected: an undocumented binary layout.

**T3. The filter mixin.**  `commands/profiling/ProfileFilterOptions` (picocli `@Mixin`, strings only, as `TimeWindowOptions` is):

- `--service`/`-s`, `--host`, `--type` (default `cpu`, parsed by `ProfileKind.parse`), `--profiler ebpf|async` (parsed by `Profiler.parse`), `--label k=v` (repeatable) and `--query`/`-q`.
- `choose(series)` runs `ProfilerSelection` (services S10) on the `series()` answer for the filter and window.  The command reads `series()` first, then `mergedTree`.
- `criteria(cluster)` gives `Filter(cluster, service, host, labels)`, or `Native(query)`.  `--query` with `--service`, `--host` or `--label` fails, naming the ones set (a list of (name, isSet) pairs, as in `tracing search`).  `--type` applies to both.
- `--label` splits on the first `=`.  The key must match `[A-Za-z_][A-Za-z0-9_]*`.  `cluster` is refused (the scope is fixed), `service_name` and `hostname` are refused naming `--service` and `--host`, and a key that starts with `__` is refused.  An empty value and a repeated key are refused.
- `describe()` gives the filter text the headers print: `service=cassandra host=db0 component=worker`, or `query={...}`, or `all services`.  `profiler` is refused as a `--label` key, naming `--profiler`.

**T4. Self and total shares.**  `services/profiling/FunctionShares.of(tree): List<FunctionShare>` (pure, iterative on `TreeWalk`).  For each distinct function name: `self` is the sum of `self` over every node with that name; `total` is the sum of `total` over the nodes with that name that have no ancestor of the same name, so a recursive function is not counted twice.  The shares are of `tree.total`.  A `cut` node is in no row.  `diff` reuses this.

**T5. `profiling top`.**  `@RequireProfileSetup @RequiresProxy`, refused on a redirect cluster.  Options: the filter mixin, the window mixin, `--sort self|total` (default `self`), `--limit`/`-n` (default 20), `--json`.

- Header: the kind, the window (`TimeOfDayText`), the filters (`describe()`), the profilers read (`ProfilerChoice.describe()`), and the total in the kind's unit.  When `truncated > 0`, a second line: `x.x% of the total is in branches below Pyroscope's node cap and is not in any row.`
- Columns `SELF%`, `TOTAL%`, `SELF`, `FUNCTION` through `TextTable`.  Percentages have one decimal.  `SELF` is `ValueText.format(value, unit)`: nanoseconds as `850µs`, `12.5ms`, `12.4s`, `20.7min`, `3.1h`; bytes as `512B`, `3.1KiB`, `3.1MiB`, `3.1GiB`, `3.1TiB`.  `FUNCTION` is the full name through `TerminalText.printable`, never shortened.
- Rows sorted by the chosen share, larger first, then by the other share, then by name.
- `--json` prints `profiling.top.v1`: `schema`, `window`, `type` (short name), `unit`, `filters` (`service`, `host`, `profiler`, `labels`, `query`, each null when unset), `profilers` (service to the profiler read, null under `--query`), `total`, `truncated`, and `functions` with `function`, `self`, `total` (raw values) and `selfPercent`, `totalPercent` (unrounded doubles), in the printed order and limit.
- An empty tree prints `ProfilingEmptyHint` with the window and filters, and exits 0.  A backend failure exits non-zero through `BackendFailureText`, `what = "profile read"`.

**T6. One tree walk.**  `services/tracing/SpanTreeWalk` is generic already (the caller gives the children).  It moves to `services/trees/TreeWalk`, renamed, with its test; the tracing callers change only their import.  `FunctionShares`, the decoder's merge, and the `tree` change's folds use it, so no profile tree is walked on the thread's call stack.

**T7. Merging services.**  Without `--service`, the read merges every service in the window, as the epic says.  The services change's labels (S0) give a process one `service_name` in both profilers, and its selection rule (S10) reads one profiler per service, so the merge counts no process twice.  Under `--query` the user's selector decides, and the header says so.

## Risks / Trade-offs

- A profile with more than 65,536 nodes above the cut loses detail to `truncated`; the header shows its share, so the loss is never hidden.
- Two type IDs (`alloc`, `lock`) cost two reads; QA records their time.

## Test plan

Every Gradle tier runs on the EC2 build servers, never on the laptop.  CI runs both tiers.  Each control is done once by the builder: break the named code, see the test fail, revert, and record it in the PR.

| Test | Tier | Control |
|---|---|---|
| `FlameGraphDecoderTest`: a golden flamegraph JSON (saved once from the integration test) decodes to the pushed stacks and values; a hand-built three-level answer with a second root and sibling offsets decodes each parent right; int64 as strings; an `other` leaf becomes a `cut` node counted in `truncated`; a total of 0 is empty; a bad name index is `BadResponse` | unit | use the delta as the absolute offset |
| `CallTreesMergeTest`: two trees merge by path; values add; a path in one only is kept | unit | match children by position |
| `FunctionSharesTest`: self summed across call sites; a recursive `r;r;x` counts `r`'s total once; shares of a total that includes `truncated`; a 10,000-deep chain does not overflow the stack | unit | sum totals over every node |
| `ProfileFilterOptionsTest`: each option reaches the criteria; `--query` with `--host` refused naming it; `--profiler` reaches the selection; each refused label key (`profiler` included) and the reason; empty value and repeated key refused; `describe()` forms | unit | drop the `--query` conflict check |
| `ValueTextTest`: each unit range and its boundary (999.96ms prints `1.0s`) | unit | pick the unit before rounding |
| `PyroscopeProfileQueryServiceTest` (`RecordingObservabilityHttp`): one request per source and ID of `alloc`, merged; each source's selector; body fields, `maxNodes` 65,536, ms window, the 130 s timeout | unit | send only the first ID; send only the first source |
| `ProfilingTopTest` (fake port): the series read comes first and its choice reaches `mergedTree`; the header names each service's profiler; default sort by self; `--sort total`; tie order; the truncation line only when `truncated > 0`; the full name kept at 300 characters; empty prints the hint and exits 0; backend failure exits non-zero with Pyroscope's message; JSON equals a golden file; `--limit 0` refused | unit | shorten names to 80 characters |
| `PyroscopeProfileQueryServiceIntegrationTest`, `mergedTree` cases (Pyroscope 2.3.1, the folded pusher from `profiling-services`): stacks `main;a;b 30`, `main;a;c 10`, `main;b 20`, `main;r;r;x 5` give exact self and total for every function; another cluster's push is not in A's tree; `--query` sees both; the agent JVM's `alloc` tree is non-empty and holds both TLAB IDs' values; an adapter built with a cap of 4 reports `truncated > 0` with `total` unchanged | integration | ignore `truncated`; drop the cluster matcher |
| Same test, double-count case: push one stack set for service `cassandra` twice, once with `profiler="ebpf"` (value 100) and once with `profiler="async"` (value 70), plus `clickhouse-server` with `ebpf` only (value 30).  `top` with no `--service` gives a total of 100 (async Cassandra plus eBPF ClickHouse) and the header `cassandra=async, clickhouse-server=ebpf`; `--profiler ebpf` gives 130 | integration | render no `profiler` matcher in the selector, so the total is 200 |

## QA for this change (on its PR)

Fixtures P1 and P2 (`profiling-services`).  Pass when:

- `profiling top --service cassandra --host db0` lists Cassandra functions (`org/apache/cassandra/...`) with plausible shares; the Grafana flame graph for the same filters and window shows the same top three self functions.
- `--sort total` puts a thread entry point near the top; `--type alloc`, `--type lock` and `--type wall` (after the wall session) each answer; `--json | jq '.functions[0]'` holds raw numbers.
- The header says `cassandra=async` while the session runs and `cassandra=ebpf` after it; `--service cassandra --profiler ebpf` answers in both windows; a whole-cluster `top` total is near the sum of the per-service totals (no double count); `--service trino --type alloc` and `--service presto` answer; a neo4j, a sysbench and a ClickHouse eBPF service each answer.
- `--service opensearch` prints the hint and exits 0.
- The longest `FUNCTION` printed equals the full frame name Grafana shows for it.
- Cost rows: time and bytes of a whole-cluster `top` with no filter over 1h and over 6h, and the `truncated` share of each.
