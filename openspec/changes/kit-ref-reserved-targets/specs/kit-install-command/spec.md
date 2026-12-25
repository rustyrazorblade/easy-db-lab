## ADDED Requirements

### Requirement: Reserved kit names are refused

`kit install` SHALL refuse the kit names `cassandra` and `opensearch` in any letter case, for `--kit`, for the name of the kit being installed (a packaged or kit-source kit), and for every kit-ref and extension value that is not a reserved value, with the message `Invalid kit name '<value>': reserved for the cluster's built-in datastore`. Kit-ref resolution SHALL apply the same refusal to an installed-kit value. `cleanup --kit`, `kit uninstall` and `platform create-pvs` SHALL apply only the plain kit-name rule. A kit-ref value equal to a reserved name in lowercase SHALL instead resolve as a reserved datastore.

#### Scenario: Installing a kit named cassandra fails
- **WHEN** `kit install --from ./tpl --kit cassandra` runs
- **THEN** the command fails with the reserved-name message and writes nothing

#### Scenario: Case variant refused
- **WHEN** `kit install --from ./tpl --kit Cassandra` runs
- **THEN** the command fails with the reserved-name message

#### Scenario: A source kit named with a reserved name is refused
- **WHEN** a kit source holds a kit named `OpenSearch` and `kit install OpenSearch` runs
- **THEN** the command fails with the reserved-name message and writes nothing

#### Scenario: Reserved value as a kit-ref is accepted
- **WHEN** `kit install temporal --target cassandra --visibility postgres` runs
- **THEN** the `--target` value is not rejected as a kit name

#### Scenario: Cleanup of the built-in Cassandra data still runs
- **WHEN** `cleanup --kit cassandra` runs on a cluster with db nodes
- **THEN** each db node runs `sudo rm -rf /mnt/db1/cassandra`
