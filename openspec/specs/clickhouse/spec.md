# ClickHouse

## Purpose

Manages ClickHouse deployment on K3s with sharding, replication, and S3 storage integration.
## Requirements
### Requirement: K8s-Based Deployment

The system MUST deploy ClickHouse clusters via Kubernetes with configurable sharding and replication.

#### Scenario: Deploy sharded cluster

- **GIVEN** a running cluster with K3s
- **WHEN** the user initializes and starts ClickHouse
- **THEN** a sharded ClickHouse cluster is deployed with distributed tables.

#### Scenario: Replica count per shard

- **GIVEN** ClickHouse configuration
- **WHEN** the user specifies a replica count per shard
- **THEN** the deployment creates the requested number of replicas.

### Requirement: S3 Storage Integration

The system MUST use the per-cluster data bucket for ClickHouse S3 storage.

#### Scenario: S3 endpoint points to data bucket

- **GIVEN** a provisioned cluster
- **WHEN** ClickHouse S3 storage is configured
- **THEN** the S3 endpoint points to the per-cluster data bucket.

#### Scenario: Local S3 caching

- **GIVEN** S3 cache options
- **WHEN** the user enables S3 caching
- **THEN** ClickHouse caches S3 data locally for faster reads.

### Requirement: Lifecycle Management

The system MUST support installing, starting, stopping, and uninstalling ClickHouse deployments. Stopping MUST preserve data; data is only deleted on uninstall. Starting after a stop MUST resume the existing dataset without any additional user steps.

#### Scenario: Stop preserves data

- **WHEN** the user runs `clickhouse stop`
- **THEN** the ClickHouseInstallation and NodePort service are deleted, but PVs and on-disk data remain.

#### Scenario: Start after stop resumes dataset

- **WHEN** data is written to ClickHouse, `clickhouse stop` is run, and then `clickhouse start` is run again
- **THEN** the previously written data is accessible without any restore step.

#### Scenario: Start after fresh install

- **WHEN** `clickhouse start` is run after a fresh install with no prior starts
- **THEN** PVs are created and the ClickHouseInstallation is deployed successfully.

#### Scenario: Status display

- **GIVEN** a running ClickHouse cluster
- **WHEN** the user checks status
- **THEN** the deployment state is displayed.

### Requirement: S3 Backup Disk Configured at Startup

The system SHALL configure an `s3_backup` disk of type `s3_plain` in the ClickHouseInstallation at `clickhouse start` time, whose endpoint is the kit's backup location (`__STORE_BACKUP_URL__`), and an `s3_disk` disk whose endpoint is the kit's data location (`__STORE_URL__`). Both use the node's own identity for credentials. The kit SHALL NOT name a cloud CLI or URI scheme.

#### Scenario: Disk endpoints on AWS

- **WHEN** the user runs `clickhouse start` on AWS
- **THEN** the `s3_backup` endpoint is `https://<account-bucket>.s3.<region>.amazonaws.com/clickhouse-backups/`
- **AND** the `s3_disk` endpoint is `https://<data-bucket>.s3.<region>.amazonaws.com/clickhouse/`

#### Scenario: Backup uses the node's identity

- **WHEN** a ClickHouse pod has the `s3_backup` disk configured
- **THEN** `BACKUP DATABASE default TO Disk('s3_backup', 'name/')` executes without explicit credentials, using the node's identity (the EC2 instance role on AWS)

### Requirement: SQL Execution

The `clickhouse sql` command SHALL execute SQL statements against a running ClickHouse cluster.
SQL execution is provided via the `sql` capability declared in `clickhouse/kit.yaml` — see the `sql capability type` requirement in the `kit-capabilities` spec.

#### Scenario: Execute inline SQL

- **WHEN** the user runs `clickhouse sql "SELECT count(*) FROM default.events"`
- **THEN** the query is submitted via JDBC and results are displayed in tabular format.

#### Scenario: Execute SQL from file

- **WHEN** the user runs `clickhouse sql --file query.sql`
- **THEN** the SQL from the file is executed.

#### Scenario: No db nodes present

- **WHEN** no db nodes exist in cluster state
- **THEN** an error is emitted before any connection is made.

### Requirement: Version Selection

The ClickHouse kit MUST accept a `--version` flag at install time to select the ClickHouse server image version. The flag MUST NOT use the prefix form `--clickhouse-version`.

#### Scenario: Install with explicit version

- **WHEN** the user runs `kit install clickhouse --version 25.4`
- **THEN** the deployed ClickHouse uses image version 25.4.

#### Scenario: Install with default version

- **WHEN** the user runs `kit install clickhouse` without `--version`
- **THEN** the kit deploys with the default version (`latest`).

### Requirement: Native endpoint declares the default database
The `clickhouse` kit's `Native` endpoint in `kit.yaml` SHALL declare `database: "default"`, so a bench kit that targets it gets `TARGET_NATIVE_DATABASE=default`.  `KitEndpoint.formatUrl` SHALL ignore the database for a `native` endpoint and return `host:port` as before.

#### Scenario: Native endpoint database parsed
- **WHEN** the built-in `clickhouse/kit.yaml` is parsed
- **THEN** its endpoint of type `native` on port 30900 has `database` equal to `default`

#### Scenario: Native endpoint URL unchanged
- **WHEN** `formatUrl("10.0.1.5")` is called on that endpoint
- **THEN** it returns `10.0.1.5:30900`

