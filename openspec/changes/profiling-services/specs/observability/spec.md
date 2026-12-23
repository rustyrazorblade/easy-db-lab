## ADDED Requirements

### Requirement: Profiling commands read this cluster's profiles

The `profiling` commands SHALL read Pyroscope on the control node with the cluster's tenant in `X-Scope-OrgID`, through the per-client SOCKS route, and SHALL scope every selector they build to the current cluster (`cluster`).  A raw `--query` selector SHALL be sent unchanged in the tenant, without the cluster scope.  They SHALL be read-only display commands: they print text with `println` and emit no event.  `--json` SHALL print one object in a documented schema we own, with a `schema` version field, never Pyroscope's response.  Each command SHALL take `--since`, or `--start` and `--end` (default the last hour), and `--limit` with a small default.  A backend failure SHALL exit non-zero with the backend's message.  An empty result SHALL exit 0 and point to `profiling services`.  On a telemetry-redirect cluster each SHALL refuse as `logs query` does.  The port SHALL be `ProfileQueryService` in `target-api`, with no backend or provider type in it.  Pyroscope SHALL accept a window of any length and any age.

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

#### Scenario: Redirect cluster
- **WHEN** a `profiling` command runs on a telemetry-redirect cluster
- **THEN** it reports that the command is unavailable there and reads no backend

### Requirement: Profile types have short names

The `profiling` commands SHALL name profile types by the short names `cpu`, `alloc`, `lock` and `wall`.  Each short name SHALL map to every Pyroscope type ID that the tool's senders write for it, in one unit: `cpu` to CPU time, `alloc` to allocated bytes inside and outside TLABs, `lock` to time blocked on monitors and on thread park, `wall` to wall-clock time.  An unknown short name SHALL fail, listing the valid names.

#### Scenario: An unknown type
- **WHEN** the user runs `profiling top --type heap`
- **THEN** the command fails, listing `cpu, alloc, lock, wall`

### Requirement: profiling services lists what sent profiles

`profiling services` SHALL print one row per service that sent profiles in the window, with `SERVICE`, `HOSTS` and `TYPES`.  `TYPES` SHALL use the short names, so each passes to `--type`.  A profile set with no `service_name` SHALL show as `(none)`; a host process SHALL be listed under the service name its sender gave it.  It SHALL take `--host` and the window options, and SHALL show no sample volume.  `--json` SHALL print the same data as structured fields, with every host and every type ID.  An empty window SHALL exit 0 and name which workloads send profiles.

#### Scenario: A database and a kit
- **GIVEN** a cluster running Cassandra and the trino kit
- **WHEN** the user runs `profiling services`
- **THEN** each service that sent profiles in the window is listed with its hosts and its short type names

#### Scenario: One host
- **WHEN** the user runs `profiling services --host db1`
- **THEN** only services with profiles from db1 are listed

#### Scenario: Nothing sent
- **WHEN** no profile arrived in the window
- **THEN** the command prints the window and the sources of profiles, and exits 0
