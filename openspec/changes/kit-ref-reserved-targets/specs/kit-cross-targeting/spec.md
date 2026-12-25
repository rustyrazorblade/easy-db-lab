## MODIFIED Requirements

### Requirement: kit-ref arg type for cross-kit targeting

A kit MAY declare one or more args of `type: kit-ref`. Each kit-ref arg SHALL accept the name of an installed kit, or one of the reserved values `cassandra` and `opensearch`. Each kit-ref arg MAY set `prefix` (default `TARGET`) and `endpoint-match` (`all`, the default, or `any`). The prefix MUST match `[A-Z][A-Z0-9]*`, MUST NOT be `STORE`, `KIT` or `CLUSTER`, and MUST be unique within the kit. At most one kit-ref arg MAY use `TARGET`. A kit that breaks these rules MUST fail to load with `Event.Kit.LoadFailed`.

#### Scenario: Two kit-ref args with distinct prefixes load
- **WHEN** a kit declares `--target` (prefix TARGET) and `--visibility` (prefix VISIBILITY)
- **THEN** the kit loads and both args are kit-ref args

#### Scenario: Duplicate prefix fails the load
- **WHEN** two kit-ref args both declare prefix `VISIBILITY`
- **THEN** the kit is skipped with `Event.Kit.LoadFailed`

#### Scenario: Invalid prefix fails the load
- **WHEN** a kit-ref arg declares prefix `visibility` or `KIT`
- **THEN** the kit is skipped with `Event.Kit.LoadFailed`

#### Scenario: endpoint-match any accepts a target with one listed type
- **WHEN** an arg lists endpoints `postgresql, cql` with `endpoint-match: any` and the target kit has only `cql`
- **THEN** the target is accepted

#### Scenario: endpoint-match any names every type when none match
- **WHEN** an arg lists `postgresql, cql` with `endpoint-match: any` and the target has neither
- **THEN** install fails naming both endpoint types

#### Scenario: endpoint-match all keeps existing behaviour
- **WHEN** an arg lists two endpoint types without `endpoint-match` and the target has only one
- **THEN** install fails naming the missing endpoint type

### Requirement: Instance directory named after bench kit and target

The instance directory SHALL be named `<kit>-<value>`, where `<value>` is the value of the kit-ref arg whose prefix is `TARGET`. A kit with no TARGET-prefixed kit-ref arg SHALL keep the existing naming.

#### Scenario: Visibility arg does not affect the instance name
- **WHEN** `kit install temporal --target cassandra --visibility postgres` runs
- **THEN** the instance directory is `temporal-cassandra`

### Requirement: TARGET_* env vars injected at start time

For each kit-ref arg with a value, every non-teardown phase SHALL receive the vars of every endpoint the referenced target serves, named with that arg's prefix only. An optional kit-ref arg with no value SHALL inject nothing. A target that cannot be served SHALL fail the phase with `Event.Kit.TargetNotServed`, carrying the reason and a remedy. An installed target whose `kit.yaml` is missing or cannot be read or decoded SHALL fail a non-teardown phase with an error naming the target kit and the file; it SHALL NOT run that phase without the target's vars. A teardown phase SHALL omit the vars and run.

#### Scenario: PostgreSQL vars use the arg prefix
- **WHEN** `--visibility postgres` uses prefix VISIBILITY
- **THEN** the phase receives `VISIBILITY_PG_HOST`, `VISIBILITY_PG_PORT`, `VISIBILITY_PG_DATABASE` and `VISIBILITY_PG_USER`, and no `TARGET_PG_*` var from that arg

#### Scenario: Two kit-ref args keep their own prefixes
- **WHEN** `--target pgA --visibility pgB` are both postgres kits
- **THEN** `TARGET_PG_HOST` is pgA's address and `VISIBILITY_PG_HOST` is pgB's

#### Scenario: Optional kit-ref arg left empty
- **WHEN** an optional kit-ref arg `--visibility` has no value
- **THEN** no `VISIBILITY_*` var is injected and nothing is resolved for it

#### Scenario: Unreadable target kit.yaml fails the phase
- **WHEN** the installed target kit's `kit.yaml` does not decode
- **THEN** the phase fails with an error naming the target kit and its `kit.yaml`, the script does not run, and the error is shown as its message alone, with no exception-class prefix

#### Scenario: Missing target kit.yaml fails the phase
- **WHEN** the recorded target kit's directory, or its `kit.yaml`, does not exist
- **THEN** the phase fails with an error naming the target kit and its `kit.yaml`, the script does not run, and the error is shown as its message alone, with no exception-class prefix

#### Scenario: Teardown continues past an unreadable target
- **WHEN** a teardown phase runs and one kit-ref target's `kit.yaml` does not decode
- **THEN** that target's vars are left out, a warning is logged, the other kit-ref args still resolve, and the phase runs

#### Scenario: CQL endpoint produces hosts, port and datacenter
- **WHEN** the target kit serves a `cql` endpoint on two nodes with `datacenter: dc1`
- **THEN** the phase receives `TARGET_CQL_HOSTS` listing both addresses, sorted and comma-separated, `TARGET_CQL_PORT` and `TARGET_CQL_DATACENTER=dc1`

#### Scenario: HTTPS endpoints produce no vars
- **WHEN** the target kit's only endpoint is `https`
- **THEN** no vars are injected for it

## ADDED Requirements

### Requirement: Reserved kit-ref values resolve to cluster datastores

The value `cassandra` SHALL refer to the cluster's built-in Cassandra, which serves the `cql` endpoint type. The value `opensearch` SHALL refer to the cluster's OpenSearch domain, which serves the `opensearch` endpoint type. Both SHALL resolve through the `ClusterDatastores` port, and their vars SHALL use the same names as a kit endpoint of the same type. A reserved value has no capabilities. A reserved value whose endpoint type does not satisfy the arg's `endpoints` and `endpoint-match` MUST fail `kit install` before anything is written.

#### Scenario: Built-in Cassandra injects CQL vars
- **WHEN** `--target cassandra` is used on a cluster with three db nodes
- **AND** `cassandra start` has run
- **THEN** the phase receives `TARGET_CQL_HOSTS` with the three private IPs, `TARGET_CQL_PORT=9042` and `TARGET_CQL_DATACENTER` set to the cluster's datacenter

#### Scenario: OpenSearch domain injects URL and signing
- **WHEN** `--visibility opensearch` is used and the domain has an endpoint
- **THEN** the phase receives `VISIBILITY_OPENSEARCH_URL`, `VISIBILITY_OPENSEARCH_SIGNING` and `VISIBILITY_OPENSEARCH_REGION`

#### Scenario: Missing domain fails as not served
- **WHEN** `--visibility opensearch` is used on a cluster with no OpenSearch domain
- **THEN** the phase fails with `Event.Kit.TargetNotServed`, naming `opensearch`, the reason and a remedy that names `opensearch start`

#### Scenario: Stopped Cassandra fails as not served
- **WHEN** `--target cassandra` is used and Cassandra is not running
- **THEN** the phase fails with `Event.Kit.TargetNotServed` before its steps run, with a remedy naming `cassandra start`

#### Scenario: Reserved type mismatch fails install
- **WHEN** `kit install sysbench --target cassandra` runs and sysbench requires `postgresql`
- **THEN** install fails naming the required endpoint type and writes no instance directory
