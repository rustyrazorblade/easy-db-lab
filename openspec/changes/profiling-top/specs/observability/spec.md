## ADDED Requirements

### Requirement: Profiling reads share one set of filters

`profiling top`, `profiling tree` and `profiling diff` SHALL take `--service` (matching `service_name`; without it the read merges every service in the window), `--host` (matching `hostname`), `--type` (default `cpu`), `--profiler ebpf|asprof`, `--label k=v` (repeatable, matching any other label) and `--query` (a raw selector, sent in the tenant).  `--query` with `--service`, `--host`, `--profiler` or `--label` SHALL fail, naming them.  `--label` SHALL refuse `cluster`, `service_name`, `hostname`, `profiler`, a name that starts with `__`, an invalid name, an empty value and a repeated key.

#### Scenario: A raw query with a filter
- **WHEN** the user runs `profiling top --query '{service_name="x"}' --host db0`
- **THEN** the command fails, naming `--host`

#### Scenario: A label that exists on one sender
- **WHEN** the user runs `profiling top --service presto --label component=worker`
- **THEN** only the Presto workers' profiles are read

#### Scenario: A label that has its own option
- **WHEN** the user runs `profiling top --label hostname=db0`
- **THEN** the command fails, naming `--host`

### Requirement: profiling top lists the hot functions

`profiling top` SHALL print one row per function in the window for the filters given, with `SELF%` (the function's own share of the total), `TOTAL%` (its share with its callees, a recursive function counted once), `SELF` (its own value in the type's unit, in a short form) and `FUNCTION` (the full name, never shortened).  A header SHALL give the type, the window, the filters, the profiler read for each service and host, any coverage note, and the total, and SHALL state the share Pyroscope truncated when there is one.  `--sort self|total` SHALL order the rows (default `self`).  The default limit SHALL be 20 rows.  `--json` SHALL give the same fields as raw numbers.

#### Scenario: A host and a type
- **WHEN** the user runs `profiling top --host db0 --type cpu`
- **THEN** the top functions of db0's CPU profile are listed with their self and total percentages, largest self share first

#### Scenario: Sort by total
- **WHEN** the user runs `profiling top --sort total`
- **THEN** the rows are ordered by total share

#### Scenario: JSON
- **WHEN** the user runs `profiling top --json`
- **THEN** the output is one `profiling.top.v1` object whose values are unformatted numbers

#### Scenario: Nothing matched
- **WHEN** no profile matches the filters in the window
- **THEN** the command prints the window, the filters and a pointer to `profiling services`, and exits 0
