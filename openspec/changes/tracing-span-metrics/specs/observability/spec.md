## ADDED Requirements

### Requirement: tracing services lists the services with spans

`tracing services` SHALL list each service that sent spans in the window, from the span metrics in Mimir, with its span count read from the duration histogram's `+Inf` bucket (the series `tracing aggregate` reads, never the calls counter, whose new series starts at 0) and its operation names, busiest first.  A series born in the window SHALL count all of its spans, including those of its first flush.  A service whose span count did not grow in the window SHALL NOT be listed.  The table SHALL show ten operations per service and the number left; `--json` SHALL list all.  `--limit` (default 20) SHALL cap the services.  The collector's span-metric series SHALL NOT expire from its memory, and SHALL carry the `host_name` of the span's own host.  Every span-metric read SHALL use the same counting rule.

#### Scenario: A stress job is running
- **GIVEN** a stress job ran against Cassandra in the last hour
- **WHEN** the user runs `tracing services`
- **THEN** `cassandra-easy-stress` is listed with a span count and its operation names

#### Scenario: One burst
- **GIVEN** a client that never sent spans before sends one burst of 7 spans in the window
- **WHEN** the user runs `tracing services`
- **THEN** the client's service is listed with a count of 7, even when the window ends before the connector's second flush

#### Scenario: A service that stopped sending
- **GIVEN** a service sent spans two hours ago and none since
- **WHEN** the user runs `tracing services --since 1h`
- **THEN** the service is not listed

### Requirement: An empty search lists the services with spans

When `tracing search` matches no trace, it SHALL print the window and the services with spans in it, and SHALL exit 0.  With no service, it SHALL say no service sent spans and that Cassandra and a managed OpenSearch domain send none today.  If the service list cannot be read, the no-traces line SHALL print and the exit code SHALL be non-zero.

#### Scenario: Wrong service name
- **WHEN** the user runs `tracing search -s cassandra-stress` and no trace matches
- **THEN** the output says no trace matched and lists the services with spans, such as `cassandra-easy-stress`, and the exit code is 0

### Requirement: tracing search --sort duration reads a floor from span metrics

`tracing search --sort duration` SHALL search above a duration floor read from the service's span-duration buckets, filtered by `--operation` and `--host` when they are set and never above `--max-duration`.  It SHALL make at most 3 searches under one deadline, the last with no floor, and SHALL state the floor and whether the result is exact, a sample of 500, or stopped at the deadline (`stopped at the 130s search deadline after 2 searches at >= 800ms`).  A search after the first that fails other than by timing out SHALL fail the command naming its number and floor and saying the earlier results are discarded.  `--limit` above 500 SHALL fail.

#### Scenario: Slowest traces
- **GIVEN** many fast traces and five slow ones in the window
- **WHEN** the user runs `tracing search -s cassandra-easy-stress --sort duration -n 5`
- **THEN** the five slow traces are printed, slowest first, with a line naming the duration floor

#### Scenario: A filter the buckets cannot express
- **WHEN** the user runs `tracing search -s s --sort duration --errors` and few error traces exist
- **THEN** the command makes at most 3 searches and prints the slowest error traces it found with a footer naming the floor

#### Scenario: JSON output has no footer or hint
- **WHEN** the user runs `tracing search -s s --sort duration --json`, or an empty search with `--json`
- **THEN** the output is only the `tracing.search.v1` object: the footer and the empty-search hint are text output only
