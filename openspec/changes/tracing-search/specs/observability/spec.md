## ADDED Requirements

### Requirement: Observability readers share one time window

`logs query` and every `tracing` command SHALL accept `--since` (default `1h`), or `--start` and `--end`.  A duration SHALL be one or more `<n><unit>` with unit `ms`, `s`, `m`, `h`, `d` or `w`.  A point SHALL be an ISO-8601 time, a local date-time or time of day read in the local zone (a time of day is today), or `-<duration>` before now.  `--since` with `--start` SHALL fail.  `--end` alone SHALL end the window and `--since` SHALL give its length.  A start that is not before its end SHALL fail, naming both times and the zone.  One parser SHALL serve every command.

#### Scenario: A relative window
- **WHEN** the user runs `logs query --start -30m --end -10m`
- **THEN** Loki is asked for the lines between 30 and 10 minutes ago only

#### Scenario: since and start together
- **WHEN** the user runs `tracing search -s x --since 2h --start 09:00`
- **THEN** the command fails as a usage error naming `--since` and `--start`

#### Scenario: A time of day later than now
- **WHEN** the local time is 08:00 and the user runs `tracing services --start 09:00`
- **THEN** the command fails, naming the resolved start, the end and the local zone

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

`tracing services` SHALL list each service with spans in the window, from the span metrics in Mimir, with its span count and its operation names, busiest first.  The table SHALL show ten operations per service and the number left; `--json` SHALL list all.  `--limit` (default 20) SHALL cap the services.

#### Scenario: A stress job is running
- **GIVEN** a stress job ran against Cassandra in the last hour
- **WHEN** the user runs `tracing services`
- **THEN** `cassandra-easy-stress` is listed with a span count and its operation names

### Requirement: tracing search finds traces by service and filters

`tracing search` SHALL build the query from `--service`/`-s` (required unless `--query`), `--operation`, `--min-duration`, `--max-duration` (the trace's duration), `--errors` (an error span anywhere in the trace), `--attr key=value` (repeatable), `--host` (the node alias, matched to `host.name`), `--limit`/`-n` (default 20) and `--sort recent|duration` (default `recent`).  `--sort duration` SHALL fetch up to 500 traces, sort them and print the top `--limit`, stating the sample size.  `--query`/`-q` SHALL be sent unchanged in the cluster's tenant, and SHALL fail with any filter option.  Each row SHALL show the trace ID, start, root service and operation, duration, span count, an error mark and the host.  An empty result SHALL exit 0 and print the services with spans in the window; with none, it SHALL say no service sent spans and that Cassandra and a managed OpenSearch domain send none.  The stress job's spans SHALL carry the node alias as `host.name`.

#### Scenario: Slowest traces
- **WHEN** the user runs `tracing search -s cassandra-easy-stress --sort duration -n 5`
- **THEN** five traces are printed, slowest first, with a line saying they are the slowest of a sample

#### Scenario: Wrong service name
- **WHEN** the user runs `tracing search -s cassandra-stress` and no trace matches
- **THEN** the output says no trace matched and lists the services with spans, such as `cassandra-easy-stress`, and the exit code is 0

#### Scenario: One host's traces
- **WHEN** the user runs `tracing search -s cassandra-easy-stress --host app0`
- **THEN** only traces with a matched span from app0 are listed
