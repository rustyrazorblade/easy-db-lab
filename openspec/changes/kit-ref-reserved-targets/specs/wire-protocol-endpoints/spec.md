## ADDED Requirements

### Requirement: cql endpoint datacenter field

A `cql` endpoint MAY declare `datacenter:`, the CQL local datacenter name that clients must use. When the field is set it SHALL be exposed as `<P>_CQL_DATACENTER`. When it is unset, the var SHALL be omitted.

#### Scenario: Datacenter declared
- **WHEN** a kit's `cql` endpoint declares `datacenter: datacenter1`
- **THEN** a kit-ref consumer receives `<P>_CQL_DATACENTER=datacenter1`

#### Scenario: Datacenter absent
- **WHEN** a kit's `cql` endpoint has no `datacenter`
- **THEN** no `<P>_CQL_DATACENTER` var is set

### Requirement: opensearch endpoint type

The endpoint `type` SHALL accept `opensearch`, an OpenSearch or Elasticsearch REST endpoint. It SHALL produce `<P>_OPENSEARCH_URL` (`scheme://host:port`, scheme default `http`), `<P>_OPENSEARCH_SIGNING` (empty for kit endpoints) and `<P>_OPENSEARCH_REGION` (empty for kit endpoints).

#### Scenario: Kit OpenSearch endpoint
- **WHEN** a kit declares an `opensearch` endpoint on port 30920
- **THEN** a consumer receives `<P>_OPENSEARCH_URL=http://<ip>:30920` and an empty `<P>_OPENSEARCH_SIGNING`
