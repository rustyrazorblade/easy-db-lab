# Stress Testing

## Purpose

Manages Cassandra stress job lifecycle including starting, stopping, monitoring, and log collection.
## Requirements
### Requirement: Stress Job Lifecycle

The system MUST support starting, stopping, and monitoring stress jobs against a Cassandra cluster.

#### Scenario: Start a stress job

- **GIVEN** a running Cassandra cluster
- **WHEN** the user starts a stress job with parameters
- **THEN** the job runs on designated stress nodes.

#### Scenario: Stop a stress job

- **GIVEN** a running stress job
- **WHEN** the user stops it
- **THEN** the job is terminated.

#### Scenario: Check stress job status

- **GIVEN** active stress jobs
- **WHEN** the user checks status
- **THEN** running jobs and their states are displayed.

### Requirement: Stress Job Monitoring

The system MUST provide log access and job listing for stress operations.  `cassandra stress logs` MUST print each log line tagged with the name of the pod it came from (for example `[stress-job-1-abc12] Running workload...`), for every pod, also when the job has one pod, and lines of different pods MUST never share a line.  Before each pod's lines it MUST print a tagged line with the pod's status, and a pod with no logs MUST print a tagged `(no logs available yet)` line.  The output of `cassandra stress info`, `list` and `fields` MUST be printed as plain text with no tag.  None of this output MUST be emitted as an event; a pod whose logs cannot be read MUST still be reported as the `Stress.PodLogFailed` error event.

#### Scenario: List stress jobs

- **GIVEN** completed or running stress jobs
- **WHEN** the user lists jobs
- **THEN** all jobs are shown with their status.

#### Scenario: Request stress job logs

- **GIVEN** a stress job
- **WHEN** the user requests logs
- **THEN** aggregated log output from the job is displayed.

#### Scenario: Logs of two pods are tagged by pod

- **GIVEN** a stress job with pods `stress-job-1-abc12` and `stress-job-1-def34`
- **WHEN** the user runs `cassandra stress logs`
- **THEN** every log line starts with `[stress-job-1-abc12] ` or `[stress-job-1-def34] `
- **AND** Redis receives no event holding the log text

#### Scenario: Stress command output is plain text

- **WHEN** the user runs `cassandra stress info KeyValue`
- **THEN** the workload's description is printed with no tag, and no event carries it

### Requirement: Observability Sidecars

The system MUST deploy observability sidecars alongside long-running stress jobs to collect metrics.

#### Scenario: OTel sidecar deployed with a long-running job

- **GIVEN** a long-running stress job
- **WHEN** the job starts
- **THEN** an OTel sidecar is deployed to scrape stress metrics and forward them to the cluster's metrics pipeline.

### Requirement: Stress job start reports its host

When `cassandra stress start` has the stress pod running, the `Stress.JobStarted` event it emits SHALL carry a `host` field: the alias of the node the stress pod runs on, for example `app0`.  The existing fields (`jobName`, `image`, `contactPoint`, `promPort`, `args`) SHALL stay.  `promPort` SHALL be the run's metrics port, in the window 9500-9599 that node tuning reserves: the Nth run takes 9500 + (N mod 100).  Run N and run N+100 on one node therefore share a port and the metrics `instance` label, and run N+100 cannot bind its metrics port when run N is still running on that node.  `metrics stream` SHALL NOT emit `Stress.JobStarted`, so each start is reported once.

#### Scenario: Start reports the host
- **WHEN** `cassandra stress start` starts a job and its pod is running on `app0`
- **THEN** the `Stress.JobStarted` event carries `host=app0` along with its existing fields

#### Scenario: The metrics port stays in the reserved window
- **WHEN** the 100th stress run starts
- **THEN** its `Stress.JobStarted` event carries `promPort=9500`

