## Context

`profiling-services` built the port, the empty hint and the shared output; `profiling-top` built `mergedTree`, `CallTree` (with `cut` nodes where Pyroscope dropped children), the filter mixin, `ValueText` and `TreeWalk`.  This design uses them and does not repeat them.  The tree reads exactly what `top` reads: the `series()` read for the profiler choice (services S10), then one `mergedTree` call.

## Goals / Non-Goals

Goals: `profiling tree`, the fold, `--focus`, the text and JSON output.
Non-goals: an inverted (bottom-up) whole-profile view, line numbers, a flame graph file.

## Decisions

**R1. The fold is pure.**  `services/profiling/CallTreeFolder.fold(tree, minPercent): List<FoldedLine>`, iterative on `TreeWalk`.  `FoldedLine` is sealed, not a data class:

- `Frame(name, self: Long?, total: Long, children)`.  `self` is null in a callers tree (R3).
- `SmallerBranches(count, total)`: the children of one parent (or the roots) whose total is below `minPercent` of the whole profile, folded into one line after the kept children.  A `cut` node counts here as one branch, whatever its size, because its frames are unknown.  When only one child is below the cutoff, it is still folded: the line says what it holds.
- `Frames(count)`: a folded chain.

Kept children are ordered by total, larger first, then by name.  A chain starts below a printed frame `P` that has exactly one kept child, no fold line, and a child at the same total as `P` (exact equality, so no self value is hidden).  It runs while each frame has exactly one kept child at the same total.  Its frames except the last fold into one `Frames(n)` line, then the last frame prints with its children.  A chain of fewer than 2 folded frames is printed as it is, because the fold line would save nothing.  The cutoff and all percentages are of the whole profile total, in the focus trees too.

**R2. Text output.**  `commands/profiling/TreeReport`: the header from `top` (type, window, filters, the profiler read per service, total, the truncation line), then one line per `FoldedLine` in pre-order: `TOTAL%` and `SELF%` right-aligned with one decimal, then two spaces per depth, then the name through `TerminalText.printable`, never shortened.  A fold line leaves both columns blank and prints `… 12 smaller branches (3.4%)` or `… 37 frames …` at its depth.  `--limit`/`-n` (default 60) caps the printed lines in pre-order; past it the report ends with `… N more lines; raise --limit or --min-percent`.  Every printed line costs one; the header does not.  `--min-percent` takes a number from 0 (inclusive) to 100 (exclusive), default 1.

**R3. `--focus`.**  `services/profiling/CallTreeFocus` (pure):

- Matching: the distinct function names of the tree (no `cut` node), case-sensitive substring.  A name equal to the text wins, so a full name pasted from `top` always resolves even when it is a substring of another name.  No match fails (exit 1): `No function in this profile contains "<text>".`  More than one fails (exit 1) and lists each match with its total share, larger first, at most 50, then `… N more`.
- The outermost occurrences of the function are the nodes of that name with no ancestor of the same name.
- Callees: one tree rooted at the function, the subtrees of every outermost occurrence merged by path (`CallTrees.merge`); a recursive call shows as a nested line.
- Callers: one inverted tree rooted at the function.  Each outermost occurrence adds its total along its path of ancestors, read upward: the root's children are the direct callers, merged by name, down to the roots of the profile.  A caller line's `SELF%` prints `-`, because a caller's own time is not what flows to the function.
- Both trees are folded by R1 with the same cutoff, and printed as `Callers of <name>:` then `Callees of <name>:`, each with its own `--limit`.

**R4. `profiling tree`.**  `@RequireProfileSetup @RequiresProxy`, refused on a redirect cluster.  Options: the filter mixin, the window mixin, `--min-percent`, `--focus`, `--limit`, `--json`.  An empty profile prints `ProfilingEmptyHint` and exits 0, before any focus match.  A backend failure exits non-zero through `BackendFailureText`, `what = "profile read"`.

**R5. JSON.**  `profiling.tree.v1`: `schema`, `window`, `type`, `unit`, `filters`, `profilers` (as in `top`), `total`, `truncated`, `minPercent`, `focus` (the matched name or null), and either `tree` or `callers` and `callees`, plus `moreLines` for each.  A node is one of `{"kind":"function","function","self","total","selfPercent","totalPercent","children"}` (`self` and `selfPercent` null in a callers tree), `{"kind":"smallerBranches","count","total","totalPercent"}` or `{"kind":"frames","count"}`, with the kind as the kotlinx.serialization class discriminator.  The JSON holds the same lines as the text, under the same `--limit`, so its nesting depth is bounded by the limit and the encoder's recursion is too.

*Alternative for the chain rule:* fold frames whose totals match to the printed precision (0.1%).  Rejected: it hides self time up to 0.05% per frame along a chain.  QA measures whether exact equality folds a real Cassandra profile to a few dozen lines (the acceptance criterion); if it does not, that is a finding for this change, not a reason to loosen the rule silently.

## Risks / Trade-offs

- JIT-inlined Java frames can carry small self values, which stop a chain; QA records the line count of the default Cassandra tree.
- A `cut` node at 1% or more prints as its own `smallerBranches` line with count 1; the truncation header line already names its share.

## Test plan

Every Gradle tier runs on the EC2 build servers, never on the laptop.  CI runs both tiers.  Each control is done once by the builder: break the named code, see the test fail, revert, and record it in the PR.  Every fold and focus test builds its `CallTree` by hand: no Pyroscope.

| Test | Tier | Control |
|---|---|---|
| `CallTreeFolderTest`, cutoff: children below 1% fold into one line with their count and summed share; `--min-percent 5` folds more; `0` folds none; roots fold too; a `cut` node is a branch; order by total then name | unit | compare against the parent's total, not the profile's |
| `CallTreeFolderTest`, chains: a 40-frame single-child chain at one total prints head, `… 39 frames …`, last; a chain broken by one self sample folds only up to it; a 2-frame chain is not folded; a chain whose last frame forks prints its children | unit | fold when totals differ |
| `CallTreeFolderTest`, depth: a synthetic 100-frame Java-like tree with three hot paths folds to under 40 lines; a 10,000-deep tree does not overflow the stack | unit | recurse on the call stack |
| `CallTreeFocusTest`: a unique substring; an exact name that is a substring of another wins; two matches fail listing both with shares; no match fails; callees merge two call sites; callers of a function called from two paths list both, with values that add to its total; recursion counted once | unit | match the first name found |
| `TreeReportTest`: the column layout, indentation, both fold line forms, `-` in callers, the `--limit` footer, a 300-character name unshortened | unit | count the header as a line |
| `ProfilingTreeTest` (fake port): options reach the read; the profiler choice reaches `mergedTree` and the header; `--min-percent 100` and `-1` refused; empty prints the hint and exits 0, even with `--focus`; two-match focus exits 1 listing both; backend failure exits non-zero; JSON (whole and focus) equals golden files | unit | exit 0 on an ambiguous focus |
| `PyroscopeProfileQueryServiceIntegrationTest`, tree case (Pyroscope 2.3.1, the folded pusher): a pushed 60-frame stack set with two hot paths and many small ones, read through `mergedTree` and folded, prints the expected lines | integration | push with a different service, so the read is empty |

## QA for this change (on its PR)

Fixtures P1 and P2 (`profiling-services`).  Pass when:

- `profiling tree --service cassandra --host db0` prints a few dozen lines: small branches and single-child chains are folded, and the hot paths match the Grafana flame graph for the same filters and window.  The line count is in the PR.
- `--focus` with a full name pasted from `profiling top` prints the callers up to a thread entry point and the callees; `--focus` with a substring that matches two functions (for example `Read`) fails and lists them.
- `--min-percent 5` is shorter than the default; `--type alloc` and the eBPF `--service cassandra --profiler ebpf` tree both answer; `--json | jq` holds the same lines.
- `--service opensearch` prints the hint and exits 0.
- Cost rows: time and bytes of the default tree over 1h.
