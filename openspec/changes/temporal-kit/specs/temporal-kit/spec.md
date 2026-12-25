## ADDED Requirements

### Requirement: Temporal kit installs the pinned official chart

The built-in `temporal` kit SHALL install `temporalio/temporal` at chart version 1.10.0 from `https://go.temporal.io/helm-charts`, with release `${KIT_NAME}`. It SHALL NOT deploy any bundled datastore or monitoring stack.

The helm step SHALL wait with a 15m timeout. Every Temporal Deployment and the schema Job SHALL run on app nodes, and the schema Job SHALL stop retrying before the helm timeout.

#### Scenario: Pinned chart
- **WHEN** the kit's helm step runs
- **THEN** it installs chart `temporal/temporal` version `1.10.0` with `--wait --timeout 15m`

#### Scenario: Pods on app nodes
- **WHEN** the chart is rendered with the kit's values
- **THEN** every Deployment and the schema Job select `type: app`, and the Job's active deadline is below 15 minutes

### Requirement: Persistence store selected by --target

`--target` SHALL accept a kit with a `postgresql` or `cql` endpoint, or `cassandra`. A CQL target SHALL configure the default store as Cassandra, with the target's hosts, port, datacenter, a per-instance keyspace and replication factor min(3, hosts), counted over every target host. For a kit CQL target, host lookup SHALL be off and the store SHALL list at most the first three sorted hosts; the built-in Cassandra SHALL list every host with host lookup on. A PostgreSQL target SHALL configure SQL with `postgres12` and a per-instance database. For a target that serves both, `--persistence` (`auto|cql|sql`, default `auto`, which prefers CQL) SHALL choose. A `--persistence` value the target cannot serve, or an unknown value, MUST fail `start` before helm runs. Store names SHALL be the instance name lowercased with `-` as `_`. The chart's schema job SHALL create the store and manage its schema.

#### Scenario: Postgres target
- **WHEN** `kit install temporal --target postgres` is started
- **THEN** the default store is SQL on database `temporal_postgres`

#### Scenario: Persistence mode the target cannot serve
- **WHEN** `--target postgres --persistence cql` is started
- **THEN** start fails naming the cql endpoint, and no helm release is created

#### Scenario: Built-in Cassandra target
- **WHEN** `--target cassandra --visibility postgres` is started on a cluster with three db nodes
- **THEN** the default store is Cassandra with keyspace `temporal_cassandra` and replication factor 3

#### Scenario: Kit CQL target on many db nodes
- **WHEN** `--target ferrosa --visibility postgres` is started and ferrosa's CQL endpoint is served on 100 db nodes
- **THEN** the default store lists the first three sorted hosts with host lookup off, and replication factor 3

### Requirement: Visibility store selected by --visibility

`--visibility` SHALL accept a kit with a `postgresql` or `opensearch` endpoint, or `opensearch`. When it is absent and the target is PostgreSQL, visibility SHALL use the target's PostgreSQL with database `<name>_visibility`. When it is absent and persistence is CQL, `start` MUST fail before helm runs, with a message naming `--visibility`. When the visibility kit serves both OpenSearch and PostgreSQL, OpenSearch SHALL be used. The OpenSearch URL's scheme, host and port SHALL come from the resolved URL. An OpenSearch visibility store whose signing is `aws-sigv4` SHALL enable `aws-request-signing`, with the given region and `aws-sdk-default` credentials.

#### Scenario: CQL without visibility fails
- **WHEN** `--target cassandra` is started without `--visibility`
- **THEN** start fails naming `--visibility`, and no helm release is created

#### Scenario: OpenSearch domain visibility
- **WHEN** `--target cassandra --visibility opensearch` is started
- **THEN** the visibility store is elasticsearch with an https URL, index `temporal_cassandra_visibility` and AWS request signing enabled

#### Scenario: Kit OpenSearch visibility
- **WHEN** `--visibility` names a kit whose opensearch endpoint is `http://<ip>:30920`
- **THEN** the visibility store uses scheme http and host `<ip>:30920`, with no request signing

### Requirement: Temporal endpoints on fixed NodePorts

The kit SHALL expose, through two NodePort Services, the frontend gRPC (7233) on NodePort 30733 as a `native` endpoint, and the Web UI (8080) on NodePort 30808 as an `http` endpoint, both on app nodes. It SHALL declare capability `temporal`.

#### Scenario: Endpoints listed
- **WHEN** `kit info temporal-postgres` runs
- **THEN** it lists `Frontend gRPC` on 30733, `Web UI` on 30808 and the `temporal` capability

### Requirement: Temporal metrics reach Mimir with a dashboard

The server pods SHALL serve Prometheus metrics on port 9090 at `/metrics`. The kit SHALL declare a pod-SD scrape job selecting the instance's frontend, history, matching and worker pods, whose metrics SHALL be stored in Mimir. The kit SHALL ship a Grafana dashboard with uid `temporal-kit`, plus METRICS.md and metrics-catalog.json produced from a live instance.

#### Scenario: Scrape job selects server pods
- **WHEN** the OTel config is generated for a running temporal instance
- **THEN** it has a pod-SD job keeping pods with `app.kubernetes.io/instance=<instance>` and component `frontend|history|matching|worker` on port 9090

#### Scenario: Dashboard shows data
- **WHEN** a namespace round trip has run against the instance
- **THEN** the `temporal-kit` dashboard shows request and persistence-latency series for the cluster

### Requirement: Stop leaves the backing store intact

`stop` SHALL uninstall the release and delete both NodePort Services. It SHALL NOT drop databases, keyspaces or indices, or stop the target kit.

#### Scenario: Restart reuses schema
- **WHEN** the instance is stopped and started again against the same target
- **THEN** the schema job finds the existing schema, and the namespace created before stop still exists
