## Why

Issue #1382 (profiling diff), part of epic #1045 (profiling command group for fast profile reads).  The question after a code or config change is "what got more expensive?".  Grafana's diff view answers it as a picture; `profiling diff` answers it as a short ranked list a script or an agent can read.  It compares two profiles, a baseline and a new one, that differ in their window, host, service or labels, and lists the functions whose share of the profile moved most.  It builds on #1379 (profiling services, plus the shared profiling base) and #1380 (profiling top: `mergedTree`, the filters and `FunctionShares`).

## What Changes

- `profiling diff`: the new side takes the usual filters and window; the baseline takes `--baseline-since`, `--baseline-start`, `--baseline-end`, `--baseline-service`, `--baseline-host` and `--baseline-label`.  Every baseline value not given is copied from the new side.  `--type` and `--query` apply to both sides.
- Columns `BASE SELF%`, `NEW SELF%`, `DELTA` (percentage points) and `FUNCTION`, sorted by the size of the change.  A function absent on one side prints `-` there.
- The header names each side's filters, window, profilers read and total, and says when the two sides read different profilers.
- It fails when no baseline option is given, or when both sides resolve to the same read.
- `--limit` (default 20) and `--json` (`profiling.diff.v1`).
- Help recipe "find what got slower"; docs for the command and its schema.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `observability`: `profiling diff`.

## Impact

- Root: `commands/profiling/ProfilingDiff.kt`, `BaselineOptions.kt`, `DiffReport.kt`, `json/DiffJson.kt`; `services/profilereads/ShareDiff.kt`; `ProfilerChoice.differences` and `SideDifference`; `ProfilerChoiceText` (the difference wording); `Constants.ProfilingQuery`.  `ProfileReader.readPair` is built in `profiling-reads`.
- No port change, no new dependency, no AWS type, no event, no configuration change.
