## ADDED Requirements

### Requirement: Observability readers share one time window

`logs query`, `spark logs` and every `tracing` command SHALL accept `--since` (default `1h`; `spark logs` `1d`), or `--start` and `--end`.  A duration SHALL be one or more `<n><unit>` with unit `ms`, `s`, `m`, `h`, `d` or `w`.  A point SHALL be `now`, `+` or `-` a duration from now, an ISO-8601 time, a local date-time or time of day read in the local zone (a time of day is today), or epoch milliseconds of 13 digits or more; shorter digits only SHALL fail.  A local time in a DST gap SHALL fail.  `--since` with `--start` SHALL fail.  `--end` alone SHALL end the window and `--since` SHALL give its length.  A start that is not before its end SHALL fail, naming both times and the zone.  One point parser SHALL serve these commands and `grafana annotate --time`.  Tempo and Loki SHALL accept any window length.  A Loki failure in `logs query` or `spark logs` SHALL exit non-zero.

#### Scenario: A relative window
- **WHEN** the user runs `logs query --start -30m --end -10m`
- **THEN** Loki is asked for the lines between 30 and 10 minutes ago only

#### Scenario: since and start together
- **WHEN** the user runs `tracing search -s x --since 2h --start 09:00`
- **THEN** the command prints one message naming `--since` and `--start`, and exits non-zero

#### Scenario: A time of day later than now
- **WHEN** the local time is 08:00 and the user runs `tracing services --start 09:00`
- **THEN** the command fails, naming the resolved start, the end and the local zone

#### Scenario: A long window
- **WHEN** the user runs `tracing search -s x --since 10d`
- **THEN** Tempo answers the search and does not refuse the window length

#### Scenario: Loki fails
- **WHEN** Loki answers `logs query` with a 500
- **THEN** the command prints the failure and exits non-zero

### Requirement: Tracing commands read this cluster's traces

The `tracing` commands SHALL read through the control node's backends with the cluster's tenant in `X-Scope-OrgID`, through the per-client SOCKS route, and SHALL scope every built query to the current cluster (`resource.cluster` in Tempo, `cluster` in Mimir).  They SHALL be read-only display commands: they print text with `println` and emit no event.  `--json` SHALL print one object in a documented schema we own, with a `schema` version field, never Tempo's OTLP.  A backend failure SHALL exit non-zero, naming the backend and its status.  On a telemetry-redirect cluster each SHALL refuse as `logs query` does.  The port SHALL be `TraceQueryService` in `target-api`, with no backend or provider type in it.

#### Scenario: Another cluster in the tenant
- **GIVEN** clusters A and B share a tenant and both sent spans of service `s`
- **WHEN** the user runs `tracing search -s s` on A
- **THEN** only A's traces are listed

#### Scenario: Redirect cluster
- **WHEN** a `tracing` command runs on a telemetry-redirect cluster
- **THEN** it reports that the command is unavailable there and reads no backend

### Requirement: tracing search finds traces by service and filters

`tracing search` SHALL build the query from `--service`/`-s` (required unless `--query`), `--operation`, `--min-duration`, `--max-duration` (the trace's duration), `--errors` (an error span anywhere in the trace), `--attr key=value` (repeatable), `--host` (the node alias, matched to `host.name`), `--limit`/`-n` (default 20) and `--sort` (default `recent`; `duration` is in the requirement on the duration floor).  `--sort recent` SHALL list the newest matching traces in the window when Tempo supports a newest-first search; otherwise it SHALL say the rows are recent matches, not the newest.  `--query`/`-q` SHALL be sent unchanged in the cluster's tenant, and SHALL fail with any filter option.  Each row SHALL show the trace ID as 32 hex digits, start, root service and operation, duration, span count, an error mark and the hosts.  The output SHALL end with a `tracing get` command for the first row whose times are ISO-8601 UTC instants.  An empty result SHALL exit 0.  The stress job's spans SHALL carry the node alias as `host.name`.

#### Scenario: One host's traces
- **WHEN** the user runs `tracing search -s cassandra-easy-stress --host app0`
- **THEN** only traces with a matched span from app0 are listed
