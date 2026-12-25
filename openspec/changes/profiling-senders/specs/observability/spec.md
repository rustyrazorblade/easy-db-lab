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

### Requirement: async-profiler uploads name their event

Every upload from the db node's async-profiler session SHALL carry `asprof_event`: the session's `-e`/`--event` name, `wall` for a session that records wall-clock samples (a bare `--wall` included), and `cpu` when the session names no event.  A chunk SHALL upload with the event of the session that wrote it, also after a switch to another mode.  Every dashboard selector that reads async-profiler CPU SHALL exclude `asprof_event="wall"`.

#### Scenario: A wall-clock session
- **WHEN** `cassandra profile start -- -e wall` runs on db0
- **THEN** its uploads carry `asprof_event="wall"`, and the CPU panels read no async-profiler CPU from db0

#### Scenario: A mode switch
- **GIVEN** a `-e wall` session on db0 wrote a chunk that is not uploaded yet
- **WHEN** the user starts a `-e cpu` session on db0
- **THEN** that chunk uploads with `asprof_event="wall"`

### Requirement: A kit's Java-agent pods carry their names from the first pod

A kit that patches its deployments for the Java agent SHALL keep the pods of a deployment that does not exist yet, or that exists without the profile-service pod label, from running until the patch is applied, so no profile is sent under `<namespace>/<container>`.  Only a NotFound SHALL count as "does not exist"; any other failure to read the deployment SHALL fail the install.  An upgrade of a patched deployment SHALL not hold its pods back.

#### Scenario: A rerun after a failed first start
- **GIVEN** a presto install whose first start failed before the patch, so the deployments exist without the label
- **WHEN** the presto kit is started again
- **THEN** the coordinator and worker are gated again, and their pods do not run until the patch

#### Scenario: The deployment cannot be read
- **WHEN** reading a presto deployment fails with an error other than NotFound
- **THEN** the install fails with that error and helm does not run


#### Scenario: A fresh Presto install
- **WHEN** the presto kit is installed and started on a cluster
- **THEN** Pyroscope holds no `default/coordinator` or `default/worker` service

