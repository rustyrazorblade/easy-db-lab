## Why

Issue #703 asks for a Temporal kit, so labs can run Temporal against the datastores easy-db-lab already provides: postgres, ferrosa, the built-in Cassandra and the OpenSearch domain. Labs can then measure those stores under a real workflow-engine load. The stores are chosen with the kit-ref plumbing from `kit-ref-reserved-targets`.

## What Changes

- New built-in kit `kits/temporal` (`type: app`), installed from the official `temporalio/temporal` Helm chart pinned at 1.10.0 (server 1.33.0), with `wait` and a 15m timeout. Chart 1.x has no bundled Cassandra, Elasticsearch, Prometheus or Grafana.
- Every Temporal pod, and the schema Job, runs on app nodes. The schema Job's retries end before the helm timeout.
- `--target <kit|cassandra>` (`cassandra` needs `cassandra start` first) (prefix TARGET, endpoints `postgresql, cql`, `endpoint-match: any`) chooses the persistence store.
- `--visibility <kit|opensearch>` (prefix VISIBILITY, endpoints `postgresql, opensearch`, `endpoint-match: any`) chooses the visibility store.
  - It defaults to the target when the target is Postgres.
  - It is required when the target is CQL, because Temporal removed Cassandra visibility in Server v1.24.
  - `opensearch` uses AWS SigV4.
- The chart's schema job creates the database or keyspace and manages the schema. Store names are per instance.
- Two NodePort Services expose the frontend gRPC (30733) and the Web UI (30808).
- Observability: OTel pod-SD scrapes the server pods' Prometheus endpoint (:9090/metrics) and sends the metrics to Mimir. A `temporal-kit` Grafana dashboard, METRICS.md and metrics-catalog.json are included.
- `stop` uninstalls the release and never touches the backing store.
- User docs page.

## Capabilities

### New Capabilities
- `temporal-kit`

### Modified Capabilities
None. This change depends on `kit-ref-reserved-targets`.

## Impact

- New `src/main/resources/com/rustyrazorblade/easydblab/kits/temporal/` (kit.yaml, lib/render-values.sh, values fragments, nodeport manifest, dashboards/temporal.json, METRICS.md, metrics-catalog.json, README.md.template).
- Tests in `src/test/kotlin/.../kits/` and `configuration/otel/TemporalKitScrapeTest`, a shell test registered in `build.gradle.kts` under `testScripts`, and one integration test.
- Docs: `docs/user-guide/temporal.md` and `docs/SUMMARY.md`.
- NodePorts 30733 and 30808 are allocated.
