## ADDED Requirements

### Requirement: Profile reads choose one profiler per service and host

`profiling top`, `tree` and `diff` SHALL read one profiler for each (service, host) pair, so no process's time is counted twice.  They SHALL read `asprof` for a pair only when its `asprof` data covers the whole window, measured from that pair's own point spacing, so a session with any `--loop` can cover it, with an allowance for the upload lag; otherwise they SHALL read `ebpf` when the pair has it.  When a pair has `asprof` data that does not cover the window, the header and `--json` SHALL say how much of the window it covers and which profiler was read.  The header and `--json` SHALL name the profiler read for each pair.  `--profiler ebpf|asprof` SHALL override the choice for every pair.  A read SHALL send no tree request when no profile matches the filter in the window, and SHALL send none for a type ID that no chosen pair has.  The coverage read SHALL read only `asprof` data.  For the CPU kind, the coverage read and every `asprof` tree read SHALL exclude `asprof_event="wall"`: Pyroscope makes CPU out of a wall-only session's RUNNABLE wall samples, so that CPU is false, and a pair whose session records wall-clock samples reads `ebpf` with the coverage note.

#### Scenario: A session on one host
- **GIVEN** an async-profiler session runs on db0 only, and eBPF profiles db0 to db2
- **WHEN** the user runs `profiling top --service cassandra`
- **THEN** db0 is read from `asprof` and db1 and db2 from `ebpf`, and the header says so

#### Scenario: A session on part of the window
- **GIVEN** an async-profiler session ran on db0 for 10 minutes of a 60-minute window
- **WHEN** the user runs `profiling top --service cassandra --host db0`
- **THEN** the `ebpf` data is read, and the header says `asprof covers 10m of 60m; ebpf used`

#### Scenario: A session over the whole window
- **GIVEN** Cassandra on db0 sent CPU profiles from both profilers over the whole window
- **WHEN** the user runs `profiling top --service cassandra --host db0`
- **THEN** only the async-profiler data is read

#### Scenario: A slow session cadence
- **GIVEN** a `cassandra profile start --loop 5m` session ran on db0 over the whole window
- **WHEN** the user runs `profiling top --service cassandra --host db0`
- **THEN** only the async-profiler data is read

#### Scenario: An override
- **WHEN** the user runs `profiling top --service cassandra --profiler ebpf`
- **THEN** only the eBPF data is read

#### Scenario: A wall-clock session
- **GIVEN** `cassandra profile start -- -e wall` runs on db0 over the whole window, and eBPF profiles db0
- **WHEN** the user runs `profiling top --service cassandra --host db0 --type cpu`
- **THEN** the `ebpf` data is read, and the header says `asprof covers 0m of 60m; ebpf used`
