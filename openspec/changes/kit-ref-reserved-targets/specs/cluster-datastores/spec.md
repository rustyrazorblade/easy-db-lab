## ADDED Requirements

### Requirement: Provider-neutral ClusterDatastores port

target-api SHALL define `ClusterDatastores`, which resolves a `ReservedDatastore` (`CASSANDRA`, `OPENSEARCH`) for a `ClusterState` to `Cql(hosts, port, datacenter)`, `OpenSearch(url, signing, region)` or `Unavailable(reason, remedy)`. The port MUST NOT reference provider SDK types; target-api's classpath holds no provider SDK and `SdkBoundaryTest` checks its classes. Root code SHALL use only the port.

#### Scenario: Port compiles without a provider SDK
- **WHEN** target-api is compiled
- **THEN** `ClusterDatastores` builds with no provider SDK on the classpath

### Requirement: Built-in Cassandra rule

target-api SHALL hold the one rule for the built-in Cassandra, used by every `ClusterDatastores` implementation and by `CqlSessionService`: the db hosts' private IPs sorted, port 9042, and the datacenter given by the cluster's snitch (the region). Cassandra counts as running when `cassandra` is in the state's running kits (`runningKits`); the rule SHALL NOT probe liveness. It SHALL resolve to Unavailable, and never throw, when there are no db hosts, when `cassandra` is not in the running kits (with a remedy naming `cassandra start`), and when the state records no region (with a remedy naming `init`). `cassandra start` and `cassandra restart` SHALL record `cassandra` in the running kits once their node operations succeed.

#### Scenario: Restart records Cassandra as running
- **WHEN** `cassandra stop` ran, then `cassandra restart` restarts every db node
- **THEN** `cassandra` is in the running kits and CASSANDRA resolves to `Cql`

#### Scenario: Built-in Cassandra running
- **WHEN** state has three db hosts in us-west-2 and `cassandra` is running
- **THEN** CASSANDRA resolves to `Cql` with the three private IPs sorted, port 9042 and datacenter `us-west-2`

#### Scenario: Cassandra not running
- **WHEN** state has db hosts and `cassandra` is not in the running kits
- **THEN** CASSANDRA resolves to `Unavailable` with a remedy naming `cassandra start`

#### Scenario: No region recorded
- **WHEN** state has db hosts, `cassandra` is running, and the state records no target or a location with no region
- **THEN** CASSANDRA resolves to `Unavailable` with a remedy naming `init`

#### Scenario: No db nodes
- **WHEN** state has no db hosts
- **THEN** CASSANDRA resolves to `Unavailable`

### Requirement: AWS implementation of ClusterDatastores

target-aws SHALL provide `AwsClusterDatastores`, bound in `AwsServicesModule`. CASSANDRA SHALL use the built-in Cassandra rule. OPENSEARCH SHALL resolve to `https://<domain endpoint>:443`, with signing `aws-sigv4` and the cluster region. With no domain it SHALL resolve to Unavailable with a remedy naming `opensearch start`, which creates a domain on the existing cluster; with no endpoint yet, to Unavailable naming the domain and its state, with a remedy naming `opensearch status`.

#### Scenario: Domain still creating
- **WHEN** state has an OpenSearch domain with no endpoint
- **THEN** OPENSEARCH resolves to `Unavailable`, naming the domain, its state and `opensearch status`

#### Scenario: Domain ready
- **WHEN** state has an OpenSearch domain with an endpoint
- **THEN** OPENSEARCH resolves to `https://<endpoint>:443`, signing `aws-sigv4` and the cluster region
