## ADDED Requirements

### Requirement: Every profile names its profiler and its process

Every profile the tool's senders write SHALL carry a `profiler` label: `ebpf` from Alloy, `asprof` from async-profiler and from the Pyroscope Java agent.  Every profile from a process on a node SHALL carry `hostname` with the node's name, the Java agent's included.  Alloy SHALL name a host process from its process: a host-run JVM daemon by its main class (a Cassandra daemon as `cassandra`), and any other process by its executable's base name.  A process whose arguments only name a daemon's main class SHALL keep its own executable's name.  A pod that runs the Java agent SHALL have one `service_name` in both profilers' data.

#### Scenario: Cassandra on a db node
- **WHEN** Cassandra runs on db0 with an async-profiler session
- **THEN** both its eBPF and its async-profiler profiles have `service_name="cassandra"` and `hostname="db0"`, with `profiler` `ebpf` and `asprof`

#### Scenario: A command that names the daemon class
- **WHEN** `pgrep -f org.apache.cassandra.service.CassandraDaemon` runs on a db node
- **THEN** its eBPF profile is named `pgrep`, not `cassandra`

#### Scenario: A Java-agent pod
- **WHEN** a Trino worker runs with the Java agent
- **THEN** its eBPF and its agent profiles both have `service_name="trino"` and the worker's node as `hostname`

### Requirement: Profile dashboards read one profiler

The Grafana dashboards that read Pyroscope SHALL select one `profiler` value through a dashboard variable, so a flame graph never merges both profilers' data for one process.

#### Scenario: Cassandra flame graph
- **WHEN** a user opens the profiling dashboard for `cassandra` with `profiler=asprof`
- **THEN** the flame graph holds only the async-profiler data
