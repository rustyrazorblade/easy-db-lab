## MODIFIED Requirements

### Requirement: Seed topics are task-oriented

The distribution SHALL ship twelve seed topics — `provisioning`, `kits`, `stress-testing`, `profiles`, `connecting`, `querying`, `observability`, `tracing`, `profiling`, `spark`, `cassandra`, and `cassandra-builds` — and each SHALL be written as task-oriented guidance describing how to perform the operation, not as a reference listing of command-line flags. The `cassandra` topic SHALL be an umbrella guide to managing the database on a running cluster — lifecycle (start, stop, restart), version selection/installation, and configuration (the Cassandra config patch-file workflow) — and SHALL point to the `stress-testing` topic for load rather than duplicating it. The `tracing` topic SHALL hold recipes for reading traces with the `tracing` commands, the `profiling` topic SHALL hold recipes for reading profiles with the `profiling` commands, and the `observability` topic SHALL point to both.

#### Scenario: Each seed topic describes how to perform its operation

- **WHEN** a user reads any of the twelve seed topics
- **THEN** the content explains how to carry out that operation step by step
- **AND** the content is not merely a list of command-line flags

#### Scenario: The observability topic points to tracing

- **WHEN** a user runs `help observability`
- **THEN** the output names `help tracing`

#### Scenario: The observability topic points to profiling

- **WHEN** a user runs `help observability`
- **THEN** the output names `help profiling`
