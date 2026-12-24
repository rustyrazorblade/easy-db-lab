## Context

`profiling-services` built the port, the type map, the selector, the shared output, `BackendCall` and the empty hint.  `profiling-reads` built `ProfileReader` (the series and coverage reads, the profiler rule per (service, host), one tree read per source, the merge, the deadline), `ProfilerChoiceText`, `CallTree` and `TreeWalk`.  This design uses them and does not repeat them.  `profiling-reads` ships in this change's PR.

## Goals / Non-Goals

Goals: `profiling top`, the filter mixin, `FunctionShares`, `ValueText`.
Non-goals: line numbers or source files (the flame graph holds function names only), pprof output, any `export`.

## Decisions

**T3. The filter mixin.**  `commands/profiling/ProfileFilterOptions` (picocli `@Mixin`, strings only, as `TimeWindowOptions` is; it holds no service):

- `--service`/`-s`, `--host`, `--type` (default `cpu`, parsed by `ProfileKind.parse`), `--profiler ebpf|asprof` (parsed by `Profiler.parseOption`), `--label k=v` (repeatable) and `--query`/`-q`.
- `criteria(cluster)` gives `Filter(cluster, service, host, labels)`, or `Native(query)`.  `--query` with `--service`, `--host`, `--profiler` or `--label` fails, naming the ones set (a list of (name, isSet) pairs, as in `tracing search`).  `--type` applies to both.
- `--label` splits on the first `=`.  The key must match `[A-Za-z_][A-Za-z0-9_]*`.  `cluster` is refused (the scope is fixed); `service_name`, `hostname` and `profiler` are refused naming `--service`, `--host` and `--profiler`; a key that starts with `__` is refused.  An empty value and a repeated key are refused.
- `describe()` gives the filter text the headers print: `service=cassandra host=db0 component=worker`, or `query={...}`, or `all services`.
- The command passes the criteria, the kind, the window and the override to `ProfileReader.read`; the mixin runs no read and no rule.

**T4. Self and total shares.**  `services/profilereads/FunctionShares.of(tree): List<FunctionShare>` (pure, iterative on `TreeWalk`).  For each distinct function name: `self` is the sum of `self` over every node with that name; `total` is the sum of `total` over the nodes with that name that have no ancestor of the same name, so a recursive function is not counted twice.  The shares are of `tree.total`.  A `cut` node is in no row.  `diff` reuses this.

**T5. `profiling top`.**  `@RequireProfileSetup @RequiresProxy`, refused on a redirect cluster.  Options: the filter mixin, the window mixin, `--sort self|total` (default `self`), `--limit`/`-n` (default 20), `--json`.

- Header: the kind, the window (`TimeOfDayText`), the filters (`describe()`), the profilers read and their notes (`ProfilerChoiceText`, or `profilers: as in --query`), and the total in the kind's unit.  When `truncated > 0`, a line: `x.x% of the total is in branches below Pyroscope's node cap and is not in any row.`
- Columns `SELF%`, `TOTAL%`, `SELF`, `FUNCTION` through `TextTable`.  Percentages have one decimal.  `FUNCTION` is the full name through `TerminalText.printable`, never shortened.
- `SELF` is `ValueText.format(value, unit)`.  Nanoseconds below one minute call `DurationText` (moved to `commands/readout/` in this change): `850µs`, `12.5ms`, `2.35s`; then `20.7min` and `3.1h`.  Bytes print as `512B`, `3.1KiB`, `3.1MiB`, `3.1GiB`, `3.1TiB`.  One formatter for durations, so tracing and profiling print the same value the same way.
- Rows sorted by the chosen share, larger first, then by the other share, then by name.
- `--json` prints `profiling.top.v1`: `schema`, `window`, `type` (short name), `unit`, `filters` (`service`, `host`, `profiler`, `labels`, `query`, each null when unset), `profilers` (each pair: `service`, `host`, `profiler`; null under `--query`), `notes` (each `service`, `hosts`, `coveredSeconds`, `windowSeconds`, `read`), `total`, `truncated`, and `functions` with `function`, `self`, `total` (raw values) and `selfPercent`, `totalPercent` (unrounded doubles), in the printed order and limit.
- An empty read (`ProfileRead.Empty`) prints `ProfilingEmptyHint` with the window and filters, and exits 0.  A backend failure exits non-zero through `BackendFailureText`, `what = "profile read"`.

**T7. Merging services.**  Without `--service`, the read merges every service in the window, as the epic says.  The senders give a process one `service_name` in both profilers, and the reads' rule reads one profiler per (service, host), so the merge counts no process twice and drops no host.  Under `--query` the user's selector decides, and the header says so.

## Risks / Trade-offs

- Two type IDs (`alloc`, `lock`) cost up to two coverage reads (only for `asprof` pairs) and two tree reads per source; QA records their time.

## Test plan

Every Gradle tier runs on the EC2 build servers, never on the laptop.  CI runs both tiers.  Each control is done once by the builder: break the named code, see the test fail, revert, and record it in the PR.

| Test | Tier | Control |
|---|---|---|
| `FunctionSharesTest`: self summed across call sites; a recursive `r;r;x` counts `r`'s total once; shares of a total that includes `truncated`; a `cut` node in no row; a 10,000-deep chain does not overflow the stack | unit | sum totals over every node |
| `ProfileFilterOptionsTest`: each option reaches the criteria; `--query` with `--host` and with `--profiler` refused naming it; each refused label key (`profiler` included) and the reason; empty value and repeated key refused; `describe()` forms | unit | drop the `--query` conflict check |
| `ValueTextTest`: each unit range and its boundary (59.996 s prints `1.0min`; the nanosecond branch below a minute equals `DurationText`) | unit | pick the unit before rounding |
| `ProfilingTopTest` (fake `ProfileReader`): the criteria, kind, window and override reach the reader; the header names each pair's profiler and prints the coverage notes; default sort by self; `--sort total`; tie order; the truncation line only when `truncated > 0`; the full name kept at 300 characters; `Empty` prints the hint and exits 0; a backend failure exits non-zero with Pyroscope's message; JSON equals a golden file; `--limit 0` refused; on a redirect cluster the reader records no call | unit | shorten names to 80 characters |

The read cases (exact tree, double count, a session on one host and on part of the window, `--label component=worker`) are `profiling-reads`' integration cases.

## QA for this change (on its PR)

Fixtures P1, P2 and P4 (`profiling-services`).  Pass when:

- `profiling top --service cassandra --host db0` lists Cassandra functions (`org/apache/cassandra/...`) with plausible shares; the Grafana flame graph for the same filters, window and `profiler` variable shows the same top three self functions.
- `--sort total` puts a thread entry point near the top; `--type alloc`, `--type lock` and `--type wall` (after the wall session) each answer; `--json | jq '.functions[0]'` holds raw numbers.
- With `--start` and `--end` inside the all-host CPU session, the header says `asprof cassandra(db0,db1,db2)`; with `--start` after the session ends, `ebpf`.  `--service cassandra --profiler ebpf` answers in both windows.
- The one-host session (P2's last step), read over a window that holds only it: the header names db0 `asprof` and db1, db2 `ebpf`, and the whole-cluster Cassandra value is near `--profiler ebpf`'s value for db1 and db2 plus `--profiler asprof`'s value for db0.  Over the default 1h window that holds part of it: db0 reads `ebpf` with the note `asprof covers …`, and the Cassandra value equals `--profiler ebpf`'s.
- A whole-cluster `top` total is near the sum of the per-service totals; `--service trino --type alloc`, `--service presto --label component=worker` and `--service presto` answer; a neo4j, a sysbench and a ClickHouse eBPF service each answer.
- The `--loop 5m` session on db1 (P2), read over a 30 min window inside it: the header names db1 `asprof` with no note.  The `--loop 10s` session on db2, read over a window that ends at `now` while it runs: db2 reads `asprof` with no note.  The PR records the gap from each pair's newest point to `now`.
- `--service opensearch` prints the hint and exits 0.
- The longest `FUNCTION` printed equals the full frame name Grafana shows for it.
- Cost rows: time and bytes of a whole-cluster `top` with no filter over 1h and over 6h, with the series, coverage and tree reads as separate rows (the debug log), and the `truncated` share of each.
- Last: the P4 100-host step, with its rows.
