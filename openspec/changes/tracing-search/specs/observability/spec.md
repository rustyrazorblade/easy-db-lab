## ADDED Requirements

### Requirement: Observability readers share one time window

`logs query`, `spark logs` and every `tracing` command SHALL accept `--since` (default `1h`; `spark logs` `1d`), or `--start` and `--end`.  A duration SHALL be one or more `<n><unit>` with unit `ms`, `s`, `m`, `h`, `d` or `w`.  A point SHALL be `now`, `+` or `-` a duration from now, an ISO-8601 time, a local date-time or time of day read in the local zone (a time of day is today), or epoch milliseconds.  A local time in a DST gap SHALL fail.  `--since` with `--start` SHALL fail.  `--end` alone SHALL end the window and `--since` SHALL give its length.  A start that is not before its end SHALL fail, naming both times and the zone.  One point parser SHALL serve these commands and `grafana annotate --time`.  Tempo and Loki SHALL accept any window length.  A Loki failure in `logs query` or `spark logs` SHALL exit non-zero.

#### Scenario: A relative window
- **WHEN** the user runs `logs query --start -30m --end -10m`
- **THEN** Loki is asked for the lines between 30 and 10 minutes ago only

#### Scenario: since and start together
- **WHEN** the user runs `tracing search -s x --since 2h --start 09:00`
- **THEN** the command fails as a usage error naming `--since` and `--start`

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

### Requirement: tracing services lists the services with spans

`tracing services` SHALL list each service that sent spans in the window, from the span metrics in Mimir, with its span count and its operation names, busiest first.  A service whose span count did not grow in the window SHALL NOT be listed.  The table SHALL show ten operations per service and the number left; `--json` SHALL list all.  `--limit` (default 20) SHALL cap the services.  The collector's span-metric series SHALL expire from its memory after 5 minutes without spans, and SHALL carry the `host_name` of the span's own host.

#### Scenario: A stress job is running
- **GIVEN** a stress job ran against Cassandra in the last hour
- **WHEN** the user runs `tracing services`
- **THEN** `cassandra-easy-stress` is listed with a span count and its operation names

#### Scenario: A service that stopped sending
- **GIVEN** a service sent spans two hours ago and none since
- **WHEN** the user runs `tracing services --since 1h`
- **THEN** the service is not listed

### Requirement: tracing search finds traces by service and filters

`tracing search` SHALL build the query from `--service`/`-s` (required unless `--query`), `--operation`, `--min-duration`, `--max-duration` (the trace's duration), `--errors` (an error span anywhere in the trace), `--attr key=value` (repeatable), `--host` (the node alias, matched to `host.name`), `--limit`/`-n` (default 20) and `--sort recent|duration` (default `recent`).  `--sort recent` SHALL list the newest matching traces in the window when Tempo supports a newest-first search; otherwise it SHALL say the rows are recent matches, not the newest.  `--sort duration` SHALL search above a duration floor read from the service's span metrics, lowering it until `--limit` traces match, and SHALL state the floor and whether the result is exact or a sample of 500.  `--limit` above 500 with `--sort duration` SHALL fail.  `--query`/`-q` SHALL be sent unchanged in the cluster's tenant, and SHALL fail with any filter option.  Each row SHALL show the trace ID as 32 hex digits, start, root service and operation, duration, span count, an error mark and the hosts.  The output SHALL end with a `tracing get` command for the first row that carries its time.  An empty result SHALL exit 0 and print the services with spans in the window; with none, it SHALL say no service sent spans and that Cassandra and a managed OpenSearch domain send none.  If the service list cannot be read, the no-traces line SHALL print and the exit code SHALL be non-zero.  The stress job's spans SHALL carry the node alias as `host.name`.

#### Scenario: Slowest traces
- **GIVEN** many fast traces and five slow ones in the window
- **WHEN** the user runs `tracing search -s cassandra-easy-stress --sort duration -n 5`
- **THEN** the five slow traces are printed, slowest first, with a line naming the duration floor

#### Scenario: Wrong service name
- **WHEN** the user runs `tracing search -s cassandra-stress` and no trace matches
- **THEN** the output says no trace matched and lists the services with spans, such as `cassandra-easy-stress`, and the exit code is 0

#### Scenario: One host's traces
- **WHEN** the user runs `tracing search -s cassandra-easy-stress --host app0`
- **THEN** only traces with a matched span from app0 are listed
