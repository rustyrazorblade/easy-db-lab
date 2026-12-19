## ADDED Requirements

### Requirement: tracing aggregate reports per-group latency and errors from span metrics

`tracing aggregate --service <s>` SHALL read the collector's span metrics in Mimir (`traces_spanmetrics_duration_milliseconds_bucket`), never the Tempo metrics generator.  `--by` SHALL default to `operation` and SHALL accept only `operation`, `status`, `method`, `route`, `http-status`, `db-system` and `host`; an unknown value SHALL fail listing the valid ones.  `--sort` SHALL accept `p99` (default), `rate` and `errors`.  Each group SHALL show its count, rate per second, error percentage, p50, p95, p99, max bucket and the trace ID of its slowest exemplar, or `-` when it has none.  Percentiles SHALL be computed from the histogram buckets with Prometheus's interpolation rule over the whole window, and SHALL equal `histogram_quantile` over the same window count for every rank below the top bucket; the header SHALL say they come from buckets, and a percentile above the top bucket SHALL print as `>10s`, not as an interpolated number.  `--json` SHALL print the documented `tracing.aggregate.v1` schema.  Exemplars SHALL be shown to reach Mimir end to end, by an integration test and on a real cluster.  The command follows the requirement "Tracing commands read this cluster's traces".

#### Scenario: Operations by p99
- **GIVEN** a stress job ran against Cassandra in the window
- **WHEN** the user runs `tracing aggregate -s cassandra-easy-stress`
- **THEN** one row per operation prints, highest p99 first, under a header saying the percentiles come from histogram buckets

#### Scenario: A percentile above the top bucket
- **GIVEN** more than 1% of a group's spans took over 10 s
- **WHEN** the user runs `tracing aggregate`
- **THEN** that group's p99 prints as `>10s`

#### Scenario: An unknown dimension
- **WHEN** the user runs `tracing aggregate -s x --by pod`
- **THEN** the command fails as a usage error listing the valid `--by` values

#### Scenario: From a group to its trace
- **GIVEN** a row shows an exemplar trace ID
- **AND** the trace's time is outside `tracing get`'s default window
- **WHEN** the user runs the `tracing get` command the footer prints
- **THEN** that trace prints
