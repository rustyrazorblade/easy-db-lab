## ADDED Requirements

### Requirement: profiling diff ranks what changed between two profiles

`profiling diff` SHALL read a baseline profile and a new profile and list the functions whose self share of their own profile changed most, with `BASE SELF%`, `NEW SELF%`, `DELTA` in percentage points and `FUNCTION`.  The new side SHALL take the usual filters and window.  The baseline SHALL take `--baseline-since`, `--baseline-start`, `--baseline-end`, `--baseline-service`, `--baseline-host` and `--baseline-label`, and every baseline value not given SHALL be copied from the new side.  A function absent on one side SHALL print `-` there.  The command SHALL fail before any read when no baseline option is given or when both sides are the same read.  For a service on both sides, both sides SHALL read the same profiler, the one both sides have (`async` first), and the command SHALL say so when that differs from a side's own choice; when the sides share no profiler for a service, the command SHALL say that the sides are not the same profiler.  `--json` SHALL give the rows and both sides' filters, profilers, windows and totals.

#### Scenario: A baseline without async data
- **GIVEN** Cassandra sent only eBPF profiles in the baseline window and both kinds in the new window
- **WHEN** the user runs `profiling diff --service cassandra --baseline-end -1h`
- **THEN** both sides read the eBPF profiles, and the command says so

#### Scenario: Yesterday as the baseline
- **WHEN** the user runs `profiling diff --service cassandra --baseline-end -1d`
- **THEN** the baseline is the same length of window one day earlier, with the same filters
- **AND** the rows are sorted by the size of the change

#### Scenario: Two hosts
- **WHEN** the user runs `profiling diff --baseline-host db0 --host db1`
- **THEN** the two hosts' profiles over the same window are compared

#### Scenario: No baseline
- **WHEN** the user runs `profiling diff` with no baseline option
- **THEN** the command fails and names the baseline options
