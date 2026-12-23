## Context

`profiling-services` built the port, the empty hint and the shared output; `profiling-top` built `mergedTree`, the filter mixin, `FunctionShares` and the header.  This design uses them and does not repeat them.  A diff is two `mergedTree` reads and a pure comparison of their shares.

## Goals / Non-Goals

Goals: `profiling diff`, the baseline options, the comparison, the text and JSON output.
Non-goals: a diff tree, a diff of absolute values ranked as the main view, more than two sides.

## Decisions

**D1. Shares, not absolute values.**  The two sides almost never hold the same total: a window of a different load, a host with more cores.  Comparing each function's share of its own side's total (`FunctionShares`, self share) shows what changed in where the time goes.  `DELTA` is `newSelf% − baseSelf%` in percentage points.  The absolute `self` values are in the JSON for a reader who wants them.

**D2. Pure comparison.**  `services/profiling/ShareDiff.of(base: List<FunctionShare>, new: List<FunctionShare>): List<ShareChange>` joins on the function name.  `ShareChange(function, baseSelf: Long?, newSelf: Long?, basePercent: Double?, newPercent: Double?, delta: Double)`; a side where the function is absent is null and counts as 0 in `delta`.  Rows sort by `|delta|` larger first, then by name, so the order is stable.  A row whose delta is exactly 0 is kept (it sorts last); `--limit` cuts.  When one side's total is 0 the command does not compare (D5).

**D3. Baseline options.**  `commands/profiling/BaselineOptions` (picocli `@Mixin`, strings only):

- `--baseline-since`, `--baseline-start`, `--baseline-end`, read by the same `TimeParser` as `TimeWindowOptions`.  None given: the baseline window is the new window.  Any given: the baseline window is resolved from them, and its default length (for `--baseline-end` or `--baseline-start` alone) is the new window's length, so `--baseline-end -1d` is "the same hour yesterday".
- `--baseline-service`, `--baseline-host`: each replaces the new side's value; not given, the new side's value is copied.
- `--baseline-label k=v` (repeatable, the rules of `--label`): any given replaces the new side's labels whole; none given copies them.
- `--query` applies to both sides, so with it only the baseline window options are allowed; `--baseline-service`, `--baseline-host` or `--baseline-label` fails naming them.

**D3a. One profiler for a service on both sides.**  `ProfilerSelection.pair(baseSeries, newSeries, kind, override)` (pure, beside the services change's rule): it runs the rule on each side, then for each service on both sides whose choices differ, picks the profiler both sides have of the kind, `async` before `ebpf`, and records a note: `cassandra: the baseline has no async profile; both sides read ebpf.`  When the sides share none (async only in one window, eBPF only in the other), each side keeps its own and the note says `cassandra: base async, new ebpf; not the same profiler.`  `--profiler` applies to both sides.  The notes print under the header and are `notes` in the JSON.  A service on one side only is read as that side chose.

**D4. Refusals.**  With no baseline option, the command fails (exit 1): `Give the baseline with a --baseline-* option: for example --baseline-end -1d.`  When both sides resolve to the same window and the same criteria, it fails: `The baseline and the new side are the same read.`  Both refusals come before any read.

**D5. `profiling diff`.**  `@RequireProfileSetup @RequiresProxy`, refused on a redirect cluster.  Options: the filter mixin, the window mixin, `BaselineOptions`, `--limit`/`-n` (default 20), `--json`.  It reads both sides' `series()`, pairs the profilers (D3a), then reads the baseline tree, then the new one.  When either side is empty, it prints which side is empty, then `ProfilingEmptyHint` for that side's filters and window, and exits 0: a diff against nothing has no rows.  A backend failure exits non-zero through `BackendFailureText`, `what = "profile read"`.

**D6. Text output.**  `commands/profiling/DiffReport`: a header of two lines, `base` and `new`, each with the window (`TimeOfDayText`), the filters (`describe()`), the profilers read and the total (`ValueText`), then the D3a notes, and under each side its truncation line when `truncated > 0`.  Then `TextTable` columns `BASE SELF%`, `NEW SELF%`, `DELTA`, `FUNCTION`: percentages with one decimal, `DELTA` signed (`+3.2`, `-0.4`), `-` for an absent side, the full name through `TerminalText.printable`, never shortened.

**D7. JSON.**  `profiling.diff.v1`: `schema`, `type`, `unit`, `base` and `new` (each `window`, `filters`, `profilers`, `total`, `truncated`), `notes`, and `functions` with `function`, `baseSelf`, `newSelf`, `baseSelfPercent`, `newSelfPercent` (null when absent) and `delta` (unrounded), in the printed order and limit.

*Alternative:* Pyroscope's `Diff` RPC, which returns both trees in one flame graph.  Rejected: it gives absolute ticks per node of a merged tree, so the share comparison still has to be computed here, and it would be a second decoder for one command.  Two `mergedTree` reads reuse what `top` already built and tested.

## Risks / Trade-offs

- A self-share diff hides a function whose callees got slower while its own time did not.  `--sort total` is not offered; the owner did not ask for it, and `profiling tree --focus` on each side shows it.
- Two reads take twice the time of `top`; QA records it.

## Test plan

Every Gradle tier runs on the EC2 build servers, never on the laptop.  CI runs both tiers.  Each control is done once by the builder: break the named code, see the test fail, revert, and record it in the PR.

| Test | Tier | Control |
|---|---|---|
| `ShareDiffTest`: a function on both sides gives the signed delta in points; one only on the new side gives `null` base and its full share as delta; sort by `|delta|` then name; a zero delta sorts last; shares of sides with different totals compare as shares | unit | compare absolute values |
| `BaselineOptionsTest`: none given fails; window only keeps the criteria; `--baseline-end -1d` alone keeps the new length; service and host replace one value each; any `--baseline-label` replaces all labels; `--query` with `--baseline-host` fails naming it; equal sides fail | unit | copy the new window when a baseline window option is set |
| `ProfilerPairTest`: base eBPF only and new async plus eBPF reads eBPF on both with a note; both async reads async with no note; base async only and new eBPF only keeps each and notes "not the same profiler"; `--profiler async` forces both; a one-side service keeps its choice | unit | keep each side's own choice when a common profiler exists |
| `DiffReportTest`: both header lines, a truncation line on one side only, `-` for an absent side, signed deltas, a 300-character name unshortened | unit | print the delta unsigned |
| `ProfilingDiffTest` (fake port): both reads carry their own criteria and windows; an empty baseline prints which side and the hint and exits 0; a failure on the second read exits non-zero; JSON equals a golden file | unit | read the new side's criteria for both |
| `PyroscopeProfileQueryServiceIntegrationTest`, diff case (Pyroscope 2.3.1, the folded pusher): push one stack set for host `a` and a changed one for host `b`; `diff --baseline-host a --host b` read through the adapter gives the expected top rows | integration | push the same set for both hosts, so every delta is 0 |

## QA for this change (on its PR)

Fixtures P1 and P2 (`profiling-services`).  Pass when:

- A Cassandra CPU diff across a load change (an idle hour as baseline, a stress hour as new, `--baseline-end` set) ranks the read or write path functions first, matching Grafana's diff view of the same windows.
- `--baseline-host db0 --host db1` under one even load gives small deltas (the PR records the largest).
- A CPU diff with the baseline before the async-profiler session and the new window during it reads `ebpf` on both sides and prints the note;
- `--type alloc` answers; `--json | jq` matches the text rows.
- No baseline option, and equal sides, both fail before any read.
- `--service opensearch` prints the empty side and the hint, and exits 0.
- Cost rows: time and bytes of a 1h diff.
