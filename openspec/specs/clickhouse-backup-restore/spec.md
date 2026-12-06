# ClickHouse Backup and Restore

## Purpose

Covers the clickhouse kit's `backup` and `restore` commands, which use ClickHouse's native BACKUP/RESTORE SQL against the kit's backup location.

## Requirements

### Requirement: User Can Back Up a Running ClickHouse Cluster

The system SHALL back up the full schema and data of a running ClickHouse cluster to a named location in the kit's backup location using ClickHouse's native BACKUP command. Without `--name`, the backup is named `backup-<yyyyMMdd-HHmmss>`.

#### Scenario: Backup a running cluster

- **WHEN** the user runs `clickhouse backup --name <name>` against a running cluster
- **THEN** the system runs `BACKUP DATABASE default TO Disk('s3_backup', '<name>/')` in the first ClickHouse server pod

#### Scenario: Backup name already exists

- **WHEN** the user runs `clickhouse backup --name <name>` and the kit's backup location holds `<name>/.backup`
- **THEN** the CLI fails, through a `store-absent` step, with the existing backup's URI and a hint to choose another name, before it runs the BACKUP command

### Requirement: User Can Restore a ClickHouse Cluster from a Named Backup

The system SHALL restore schema and data into a running ClickHouse cluster from a named backup in the kit's backup location.

#### Scenario: Restore from a named backup

- **WHEN** the user runs `clickhouse restore --name <name>` against a running cluster
- **THEN** the system drops stale Keeper replica entries of replicated tables that no longer exist locally
- **AND** runs `RESTORE DATABASE default FROM Disk('s3_backup', '<name>/')`

#### Scenario: Restore from a missing backup

- **WHEN** the user runs `clickhouse restore --name <name>` and no backup with that name exists
- **THEN** the command fails with ClickHouse's error

### Requirement: Backup Location Is Decoupled from Cluster Lifecycle

Backups SHALL be stored in the kit's backup location, `<account-bucket>/clickhouse-backups/<name>/`, independent of any cluster prefix, so they persist across cluster runs.

#### Scenario: Backup persists across cluster teardown

- **WHEN** a cluster is torn down after a backup
- **THEN** the backup remains in the account bucket under `clickhouse-backups/<name>/`
