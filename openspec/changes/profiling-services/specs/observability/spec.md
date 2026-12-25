## ADDED Requirements

### Requirement: Profiling commands read this cluster's profiles

The `profiling` commands SHALL read Pyroscope on the control node with the cluster's tenant in `X-Scope-OrgID`, through the per-client SOCKS route, and SHALL scope every selector they build to the current cluster (`cluster`).  A raw `--query` selector SHALL be sent unchanged in the tenant, without the cluster scope.  They SHALL be read-only display commands: they print text with `println` and emit no event.  `--json` SHALL print one object in a documented schema we own, with a `schema` version field, never Pyroscope's response.  Each command SHALL take `--since`, or `--start` and `--end` (default the last hour).  The commands that list functions SHALL take `--limit` with a small default; `profiling services` SHALL list every row.  A backend failure SHALL exit non-zero with the backend's message.  An empty result SHALL exit 0 and point to `profiling services`.  On a telemetry-redirect cluster each SHALL refuse as `logs query` does.  The port SHALL be `ProfileQueryService` in `target-api`, with no backend or provider type in it.  Pyroscope SHALL accept a window of any length and any age.

#### Scenario: Another cluster in the tenant
- **GIVEN** clusters A and B share a tenant and both sent profiles of service `s`
- **WHEN** the user runs `profiling services` on A
- **THEN** only A's hosts are listed for `s`

#### Scenario: A long window
- **WHEN** the user runs `profiling services --since 2d`
- **THEN** Pyroscope answers and does not refuse the window length

#### Scenario: Pyroscope fails
- **WHEN** Pyroscope answers a `profiling` read with an error
- **THEN** the command prints Pyroscope's message, names the window, and exits non-zero

#### Scenario: Pyroscope times out
- **WHEN** a `profiling` read times out
- **THEN** the command reports a timeout of the named read and exits non-zero

#### Scenario: Redirect cluster
- **WHEN** a `profiling` command runs on a telemetry-redirect cluster
- **THEN** it reports that the command is unavailable there and reads no backend

### Requirement: Profiling commands read only Pyroscope's query API

The `profiling` commands SHALL read profile data only from Pyroscope's query API on the control node.  They SHALL NOT read async-profiler output on the nodes: no JFR file, no `cassandra profile fetch`, no SSH command and no file or object copy.  An architecture test SHALL fail when a class of the profiling read path depends on a node, file or object-store access type.

#### Scenario: A running async-profiler session
- **GIVEN** an async-profiler session runs on db0 and its newest chunks are not yet uploaded
- **WHEN** the user runs `profiling top --service cassandra --host db0`
- **THEN** the command reads only what Pyroscope holds and opens no connection to db0

### Requirement: Profile types have short names

The `profiling` commands SHALL name profile types by the short names `cpu`, `alloc`, `lock` and `wall`.  Each short name SHALL map to every Pyroscope type ID that the tool's senders write for it, in one unit: `cpu` to CPU time, `alloc` to allocated bytes inside and outside TLABs, `lock` to time blocked on monitors and on thread park, `wall` to wall-clock time.  An unknown short name SHALL fail, listing the valid names.

#### Scenario: An unknown type
- **WHEN** the user runs `profiling top --type heap`
- **THEN** the command fails, listing `cpu, alloc, lock, wall`

### Requirement: profiling services lists what sent profiles

`profiling services` SHALL print one row per `service_name` value that sent profiles in the window, printed as stored, with `SERVICE`, `HOSTS`, `PROFILERS` and `TYPES`, and SHALL print every row.  `TYPES` SHALL use the short names, so each passes to `--type`.  It SHALL take `--host` and the window options, and SHALL show no sample volume.  `--json` SHALL print the same data as structured fields, with every host, every profiler and every type ID.  An empty window SHALL exit 0 and name which workloads send profiles.

#### Scenario: A database and a kit
- **GIVEN** a cluster running Cassandra with an async-profiler session and the trino kit
- **WHEN** the user runs `profiling services`
- **THEN** `cassandra` and `trino` are each listed with their hosts, the profilers `asprof,ebpf` and their short type names

#### Scenario: Many host processes
- **GIVEN** 40 host processes and the trino kit sent profiles in the window
- **WHEN** the user runs `profiling services`
- **THEN** every service is listed, `trino` included

#### Scenario: One host
- **WHEN** the user runs `profiling services --host db1`
- **THEN** only services with profiles from db1 are listed

#### Scenario: Nothing sent
- **WHEN** no profile arrived in the window
- **THEN** the command prints the window and the sources of profiles, and exits 0
