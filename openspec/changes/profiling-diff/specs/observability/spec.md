## ADDED Requirements

### Requirement: profiling diff ranks what changed between two profiles

`profiling diff` SHALL read a baseline profile and a new profile and list the functions whose self share of their own profile changed most, with `BASE SELF%`, `NEW SELF%`, `DELTA` in percentage points and `FUNCTION`.  The new side SHALL take the usual filters and window.  The baseline SHALL take `--baseline-since`, `--baseline-start`, `--baseline-end`, `--baseline-service`, `--baseline-host` and `--baseline-label`, and every baseline value not given SHALL be copied from the new side.  A function absent on one side SHALL print `-` there.  The command SHALL fail before any read when no baseline option is given or when both sides are the same read.  Each side SHALL choose its profilers on its own, per (service, host), by the rule of the profile reads, and the command SHALL say, for each service, when the profilers read differ between the two sides.  `--json` SHALL give the rows and both sides' filters, profilers, windows and totals.

#### Scenario: A baseline without async-profiler data
- **GIVEN** Cassandra on db0 sent only eBPF profiles in the baseline window, and both kinds over the whole new window
- **WHEN** the user runs `profiling diff --service cassandra --host db0 --baseline-end -1h`
- **THEN** the baseline reads `ebpf`, the new side reads `asprof`, and the command says that the sides differ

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
