## Context

`profiling-services` built the port, the empty hint and the shared output; `profiling-reads` built `ProfileReader` and the profiler rule per (service, host); `profiling-top` built the filter mixin, `FunctionShares` and the header.  This design uses them and does not repeat them.  A diff is one `ProfileReader.readPair` (built and tested in `profiling-reads`) and a pure comparison of the two sides' shares.

## Goals / Non-Goals

Goals: `profiling diff`, the baseline options, the comparison, the text and JSON output.
Non-goals: a diff tree, a diff of absolute values ranked as the main view, more than two sides.

## Decisions

**D1. Shares, not absolute values.**  The two sides almost never hold the same total: a window of a different load, a host with more cores.  Comparing each function's share of its own side's total (`FunctionShares`, self share) shows what changed in where the time goes.  `DELTA` is `newSelf% − baseSelf%` in percentage points.  The absolute `self` values are in the JSON for a reader who wants them.

**D2. Pure comparison.**  `services/profilereads/ShareDiff.of(base: List<FunctionShare>, new: List<FunctionShare>): List<ShareChange>` joins on the function name.  `ShareChange(function, baseSelf: Long?, newSelf: Long?, basePercent: Double?, newPercent: Double?, delta: Double)`; a side where the function is absent is null and counts as 0 in `delta`.  Rows sort by `|delta|` larger first, then by name, so the order is stable.  A row whose delta is exactly 0 is kept (it sorts last); `--limit` cuts.  When one side's total is 0 the command does not compare (D5).

**D3. Baseline options.**  `commands/profiling/BaselineOptions` (picocli `@Mixin`, strings only):

- `--baseline-since`, `--baseline-start`, `--baseline-end`, read by the same `TimeParser` as `TimeWindowOptions`.  Both windows resolve against one `Clock.fixed(clock.instant(), zone)`, so `--since 1h --baseline-since 1h` is one window, not two a few ms apart.  None given: the baseline window is the new window.  Any given: the baseline window is resolved from them, and its default length (for `--baseline-end` or `--baseline-start` alone) is the new window's length, so `--baseline-end -1d` is "the same hour yesterday".
- `--baseline-service`, `--baseline-host`: each replaces the new side's value; not given, the new side's value is copied.
- `--baseline-label k=v` (repeatable, the rules of `--label`): any given replaces the new side's labels whole; none given copies them.
- `--query` applies to both sides, so with it only the baseline window options are allowed; `--baseline-service`, `--baseline-host` or `--baseline-label` fails naming them.

**D3a. The profiler rule, per side (owner decision).**  `ProfileReader.readPair` applies the reads' rule to each side on its own, per (service, host), with that side's window and filters; `--profiler` applies to both sides.  It does not make the sides agree.  `ProfilerChoice.differences(base, new)` (pure) gives one typed `SideDifference(service, base, new)` per service whose profilers read differ between the sides, each side's pairs grouped by profiler.  `ProfilerChoiceText` words it: `cassandra: base ebpf(db0), new asprof(db0)`.  Each side's coverage notes print too.  The notes print under the header and are `notes` in the JSON.

**D4. Refusals.**  With no baseline option, the command fails (exit 1): `Give the baseline with a --baseline-* option: for example --baseline-end -1d.`  When both sides resolve to the same window and the same criteria, it fails: `The baseline and the new side are the same read.`  Both refusals come before any read.

**D5. `profiling diff`.**  `@RequireProfileSetup @RequiresProxy`, refused on a redirect cluster.  Options: the filter mixin, the window mixin, `BaselineOptions`, `--limit`/`-n` (default 20), `--json`.  It calls `ProfileReader.readPair` (D3a): the baseline's reads, then the new side's, each side under its own `READ_DEADLINE`, so a long diff has the budget of two `top` reads.  When either side is empty, it prints which side is empty, then `ProfilingEmptyHint` for that side's filters and window, and exits 0: a diff against nothing has no rows.  A backend failure exits non-zero through `BackendFailureText`, `what = "profile read"`.

**D6. Text output.**  `commands/profiling/DiffReport`: a header of two lines, `base` and `new`, each with the window (`TimeOfDayText`), the filters (`describe()`), the profilers read and the total (`ValueText`), then the D3a notes, and under each side its truncation line when `truncated > 0`.  Then `TextTable` columns `BASE SELF%`, `NEW SELF%`, `DELTA`, `FUNCTION`: percentages with one decimal, `DELTA` signed (`+3.2`, `-0.4`), `-` for an absent side, the full name through `TerminalText.printable`, never shortened.

**D7. JSON.**  `profiling.diff.v1`: `schema`, `type`, `unit`, `base` and `new` (each `window`, `filters`, `profilers`, `total`, `truncated`), `notes`, and `functions` with `function`, `baseSelf`, `newSelf`, `baseSelfPercent`, `newSelfPercent` (null when absent) and `delta` (unrounded), in the printed order and limit.

*Alternative:* Pyroscope's `Diff` RPC, which returns both trees in one flame graph.  Rejected: it gives absolute ticks per node of a merged tree, so the share comparison still has to be computed here, and it would be a second decoder for one command.  Two reads reuse what `top` already built and tested.

## Risks / Trade-offs

- A self-share diff hides a function whose callees got slower while its own time did not.  `--sort total` is not offered; the owner did not ask for it, and `profiling tree --focus` on each side shows it.
- Two reads take twice the time of `top`; QA records it, and P4 records the 1h, 24h and 7d diff.

## Test plan

Every Gradle tier runs on the EC2 build servers, never on the laptop.  CI runs both tiers.  Each control is done once by the builder: break the named code, see the test fail, revert, and record it in the PR.

| Test | Tier | Control |
|---|---|---|
| `ShareDiffTest`: a function on both sides gives the signed delta in points; one only on the new side gives `null` base and its full share as delta; sort by `|delta|` then name; a zero delta sorts last; shares of sides with different totals compare as shares | unit | compare absolute values |
| `BaselineOptionsTest`: none given fails; `--baseline-since 1h` with the default `--since 1h` is refused as the same read, through the real resolution on one clock; window only keeps the criteria; `--baseline-end -1d` alone keeps the new length; service and host replace one value each; any `--baseline-label` replaces all labels; `--query` with `--baseline-host` fails naming it; equal sides fail | unit | copy the new window when a baseline window option is set |
| `ProfilerChoiceDifferencesTest`: the same choice on both sides gives no note; base eBPF and new asprof on db0 gives one `SideDifference` for `cassandra` (worded `cassandra: base ebpf(db0), new asprof(db0)`); `--baseline-host db0 --host db1` with eBPF on both gives no note; a service on one side only gives no note | unit | compare by service and host, so two hosts with the same profiler give a note |
| `DiffReportTest`: both header lines, a truncation line on one side only, `-` for an absent side, signed deltas, a 300-character name unshortened | unit | print the delta unsigned |
| `ProfilingDiffTest` (fake `ProfileReader`): both sides carry their own criteria and windows; an empty baseline, and an empty new side, each print which side and the hint and exit 0; a failure on the second side exits non-zero; the difference notes reach the header; JSON equals a golden file; no baseline option, and equal sides, fail with the fake recording no call | unit | read the new side's criteria for both |
| `PyroscopeProfileQueryServiceIntegrationTest`, diff case (Pyroscope 2.3.1, the folded pusher): push one stack set for host `a` and a changed one for host `b`; `diff --baseline-host a --host b` read through the adapter gives the expected top rows | integration | push the same set for both hosts, so every delta is 0 |

## QA for this change (on its PR)

Fixtures P1, P2 and P4 (`profiling-services`).  Pass when:

- A Cassandra CPU diff across a load change (an idle hour as baseline, a stress hour as new, `--baseline-end` set) ranks the read or write path functions first, matching Grafana's diff view of the same windows.
- `--baseline-host db0 --host db1` under one even load gives small deltas (the PR records the largest).
- A CPU diff with the baseline before the async-profiler session and the new window inside it reads `ebpf` for the baseline and `asprof` for the new side, and prints the difference note.
- `--type alloc` answers; `--json | jq` matches the text rows.
- No baseline option, and equal sides, both fail before any read.
- `--service opensearch` prints the empty side and the hint, and exits 0.
- Cost rows: time and bytes of a 1h diff, with each side's series, coverage and tree reads as separate rows.
- Last: the P4 diff rows over 1h, 24h and 7d (pushed again if this is not the `profiling-top` cluster).
