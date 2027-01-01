# Pyroscope Configuration Parameters

Reference for Pyroscope server configuration. Source: [Grafana Pyroscope docs](https://grafana.com/docs/pyroscope/latest/configure-server/reference-configuration-parameters/).

## How Configuration Works

Pyroscope is configured via a YAML file (`-config.file` flag) or CLI flags. CLI flags take precedence over YAML values. Environment variables can be used with `-config.expand-env=true` using `${VAR}` or `${VAR:-default}` syntax.

View the effective config at the `/api/v1/status/config` HTTP API endpoint (Pyroscope 2.3.1; `/config` returns 404).

## Key Configuration Sections

### Top-Level

```yaml
# Modules to load. 'all' enables single-binary mode.
[target: <string> | default = "all"]

api:
  [base-url: <string> | default = ""]
```

### Server

HTTP on port **4040** (default), gRPC on port **9095** (default).

```yaml
server:
  [http_listen_address: <string> | default = ""]
  [http_listen_port: <int> | default = 4040]
  [grpc_listen_port: <int> | default = 9095]
  [graceful_shutdown_timeout: <duration> | default = 30s]
  [http_server_read_timeout: <duration> | default = 1m]
  [http_server_write_timeout: <duration> | default = 1m]
  # Pyroscope doubles both HTTP server timeouts when the query frontend runs (always, with -target=all).
  [http_server_idle_timeout: <duration> | default = 2m]
  [log_format: <string> | default = "logfmt"]  # logfmt or json
  [log_level: <string> | default = "info"]      # debug, info, warn, error
  [grpc_server_max_recv_msg_size: <int> | default = 4194304]
  [grpc_server_max_send_msg_size: <int> | default = 4194304]
  [grpc_server_max_concurrent_streams: <int> | default = 100]
```

### PyroscopeDB (Local Storage)

```yaml
pyroscopedb:
  # Directory for local storage
  [data_path: <string> | default = "./data"]
  # Max block duration
  [max_block_duration: <duration> | default = 1h]
  # Row group target size (uncompressed)
  [row_group_target_size: <int> | default = 1342177280]
  # Partition label for symbols
  [symbols_partition_label: <string> | default = ""]
  # Disk retention: minimum free disk (GiB)
  [min_free_disk_gb: <int> | default = 10]
  # Disk retention: minimum free percentage
  [min_disk_available_percentage: <float> | default = 0.05]
  # How often to enforce retention
  [enforcement_interval: <duration> | default = 5m]
  # Disable retention enforcement
  [disable_enforcement: <boolean> | default = false]
```

### Storage (Object Storage Backend)

Supported backends: `s3`, `gcs`, `azure`, `swift`, `filesystem`, `cos`.

```yaml
storage:
  [backend: <string> | default = ""]
  [prefix: <string> | default = ""]

  s3:
    [endpoint: <string> | default = ""]
    [region: <string> | default = ""]
    [bucket_name: <string> | default = ""]
    [secret_access_key: <string> | default = ""]
    [access_key_id: <string> | default = ""]
    [insecure: <boolean> | default = false]
    [signature_version: <string> | default = "v4"]
    [bucket_lookup_type: <string> | default = "auto"]
    # Our deployment leaves access_key_id/secret_access_key empty to use
    # the default AWS SDK credential chain (env vars, IMDS).
    sse:
      [type: <string> | default = ""]           # SSE-KMS or SSE-S3
      [kms_key_id: <string> | default = ""]
      [kms_encryption_context: <string> | default = ""]

  gcs:
    [bucket_name: <string> | default = ""]
    [service_account: <string> | default = ""]

  azure:
    [account_name: <string> | default = ""]
    [account_key: <string> | default = ""]
    [container_name: <string> | default = ""]

  filesystem:
    [dir: <string> | default = "./data-shared"]
```

### Distributor

```yaml
distributor:
  [pushtimeout: <duration> | default = 5s]
  ring:
    kvstore:
      [store: <string> | default = "memberlist"]  # consul, etcd, inmemory, memberlist, multi
```

### Ingester

```yaml
ingester:
  lifecycler:
    ring:
      kvstore:
        [store: <string> | default = "consul"]
      [heartbeat_timeout: <duration> | default = 1m]
      [replication_factor: <int> | default = 1]
    [num_tokens: <int> | default = 128]
    [heartbeat_period: <duration> | default = 5s]
```

### Querier

```yaml
querier:
  # Time after which queries go to storage instead of ingesters
  [query_store_after: <duration> | default = 4h]
```

### Compactor

```yaml
compactor:
  [block_ranges: <list of durations> | default = 1h0m0s,2h0m0s,8h0m0s]
  [data_dir: <string> | default = "./data-compactor"]
  [compaction_interval: <duration> | default = 30m]
  [compaction_concurrency: <int> | default = 1]
  [deletion_delay: <duration> | default = 12h]
  [downsampler_enabled: <boolean> | default = false]
```

### Limits (Per-Tenant)

```yaml
limits:
  # Ingestion rate limit (MB/s)
  [ingestion_rate_mb: <float> | default = 4]
  [ingestion_burst_size_mb: <float> | default = 2]
  # Label constraints
  [max_label_name_length: <int> | default = 1024]
  [max_label_value_length: <int> | default = 2048]
  [max_label_names_per_series: <int> | default = 30]
  # Profile constraints
  [max_profile_size_bytes: <int> | default = 4194304]
  [max_profile_stacktrace_samples: <int> | default = 16000]
  [max_profile_stacktrace_depth: <int> | default = 1000]
  # Series limits
  [max_global_series_per_tenant: <int> | default = 5000]
  # Query limits
  [max_query_lookback: <duration> | default = 1w]
  [max_query_length: <duration> | default = 1d]
  [max_flamegraph_nodes_default: <int> | default = 8192]
  [max_flamegraph_nodes_max: <int> | default = 1048576]
  # Retention
  [compactor_blocks_retention_period: <duration> | default = 0s]
  # Ingestion time bounds
  [reject_older_than: <duration> | default = 1h]
  [reject_newer_than: <duration> | default = 10m]
  # Relabeling
  [ingestion_relabeling_rules: <list of Configs> | default = []]
  [sample_type_relabeling_rules: <list of Configs> | default = []]
```

### Self-Profiling

```yaml
self_profiling:
  # Disable push profiling in single-binary mode
  [disable_push: <boolean> | default = false]
  [mutex_profile_fraction: <int> | default = 5]
  [block_profile_rate: <int> | default = 5]
```

### Memberlist (Gossip)

```yaml
memberlist:
  [bind_port: <int> | default = 7946]
  [join_members: <list of strings> | default = []]
  [gossip_interval: <duration> | default = 200ms]
  [gossip_nodes: <int> | default = 3]
  [leave_timeout: <duration> | default = 20s]
```

### Tracing

```yaml
tracing:
  [enabled: <boolean> | default = true]
```

### Multi-Tenancy

```yaml
# Require X-Scope-OrgId header; false = use "anonymous" tenant
[multitenancy_enabled: <boolean> | default = false]
```

### Embedded Grafana

```yaml
embedded_grafana:
  [data_path: <string> | default = "./data/__embedded_grafana/"]
  [listen_port: <int> | default = 4041]
  [pyroscope_url: <string> | default = "http://localhost:4040"]
```

## Port Summary

| Service | Port | Protocol |
|---------|------|----------|
| HTTP API | 4040 | HTTP |
| gRPC | 9095 | gRPC |
| Memberlist gossip | 7946 | TCP/UDP |
| Embedded Grafana | 4041 | HTTP |

## Relevant to Our Deployment

Our Pyroscope deployment (`configuration/pyroscope/PyroscopeManifestBuilder.kt`, image `grafana/pyroscope:2.3.1`) uses:
- **Pure v2 storage** — `architecture_storage: v2`. The default, `v1-v2-dual`, writes every profile twice.
- **Native multi-tenancy** — `multitenancy_enabled: true`. Every writer sends the cluster's tenant in `X-Scope-OrgID`; the Grafana datasource sends it on every query.
- **Account bucket, `pyroscope/` root** — v2 lays out its own `segments/` and blocks under it. The cluster may delete under it: v2 compaction removes the segments it merged into a block. The cluster may also delete under `mimir/`, `loki/` and `tempo/`, where only the lease-holding [account compactor](../user-guide/compactor.md) removes the sources it merged. Nothing is written to the per-cluster data bucket. S3 auth uses IAM role credentials via IMDS (no explicit keys).
- **No deletion by age** — `metastore.index.cleanup_interval: 0s` turns off the index cleanup that drives v2 retention, and `limits.retention_period: 0s` means data is never deleted (the v2.2+ default is 31 days). v2 compaction stays on; it merges this cluster's segments into blocks and keeps their data.
- **Metastore on the node** — `metastore.data_dir`, `metastore.raft.dir` and `metastore.raft.snapshots_dir` live under `/data`, a hostPath at `/mnt/db1/pyroscope`. v2 finds blocks only through this index and cannot rebuild it from S3, so it must survive pod restarts.
- **Profile limits sized for large busy nodes** — Pyroscope rejects a whole profile that is over a limit, so these are raised from the defaults. Measured on edbl-ab1172 (64 vCPUs) on 2026-11-07: a data node sent an eBPF profile with 18,995 samples, over the default of 16,000, and every data-node profile was lost.
    - `max_profile_stacktrace_samples: 300000`. An eBPF profile holds one sample per distinct stack in its window, so it holds at most `sample_rate` (97 Hz) × `collect_interval` (15 s) × vCPUs samples: 1,455 per vCPU. The default of 16,000 covers 11 vCPUs with every tick on a distinct stack. 300,000 covers a 192-vCPU node (279,360), and is 15 times the measured case.
    - `max_profile_size_bytes: 83886080` (80 MiB, default 4 MiB). This is the uncompressed size, and it must let a profile at the sample limit through: 256 bytes a sample. A 19,000-sample pprof with 60-frame stacks measures 226 bytes a sample. It stays under the 100 MiB gRPC message cap of the single binary, because the distributor forwards each profile to the segment writer in one message.
    - `ingestion_burst_size_mb: 128` (was 32). The distributor's token bucket refuses any push larger than its burst, so the burst must hold the largest allowed profile. The sustained rate stays at `ingestion_rate_mb: 16`.
    - Cost, measured on 2.3.1 with one push at a time: a 19,000-sample (4 MiB) profile adds no visible heap; a 100,000-sample (15 MiB) profile peaks at about 0.6 GiB of heap; a 300,000-sample (42 MiB) profile peaks at about 1.5 GiB. The heap is freed after the push. Only a very large node at full load sends profiles near the limit; a typical node sends a few hundred samples.
    - `max_profile_stacktrace_depth` (1000) and `max_profile_symbol_value_length` (65535) stay at their defaults. Pyroscope 2.3.1 truncates a deeper stack or a longer symbol; it does not reject the profile.
    - `PyroscopeManifestBuilderTest` checks these relations, and `PyroscopeIndexDurabilityIntegrationTest` checks that the real binary stores a 20,000-sample profile and refuses one sample over the rendered limit.
- **Query limits off** — `limits.max_query_length: 0` and `limits.max_query_lookback: 0` (defaults 1d and 1w). With the defaults, Pyroscope 2.3.1 refuses a query window longer than 24h with a 400 (`the query time range exceeds the limit (max_query_length, ...)`). A window that starts more than 7 days ago is moved to the 7-day limit without an error, so an old window reads as empty. Both break `profiling` reads over a long window. With the limits off, only the query timeout bounds a very wide window; a read that passes it fails with the timeout advice.
- **Query timeouts raised** — the server runs with a 2m read timeout, a 2m15s write timeout and a 2m `query_backend.client_timeout` (default 30s). Pyroscope 2.3.1 doubles both server timeouts when its query frontend runs, and the single binary always runs it, so `config.yaml` sets half of each: `server.http_server_read_timeout: 1m` (the default) and `server.http_server_write_timeout: 1m7.5s` (default 1m). The configuration dump at `/api/v1/status/config` shows the running values. Under the v2 storage the client timeout is in effect the query timeout: it bounds the frontend's call to the query backend, and a query that exceeds it gets a 504 with a JSON body. The write timeout is 15 s above the client timeout, so that 504 reaches the caller. Go starts the write deadline before the handler's timeout, so with equal values the write timeout fires first: the server closes the connection and the caller sees no body. The CLI's read timeout is 150 s, above the write timeout, so Pyroscope's own error arrives first.
- **Single-binary mode** (`target: all`), **port 4040** for the HTTP API and the UI. With multi-tenancy on, the UI asks for a tenant on first visit (**Enter a Tenant ID**); enter the cluster's tenant (`init --tenant`, default `default`). It is kept per browser in localStorage (`pyroscope:tenantID`) and sent as `X-Scope-OrgID`; a link cannot preselect it. See [Profiling](../user-guide/profiling.md#pyroscope-ui).
- Config values substituted at build time via TemplateService (`__ACCOUNT_BUCKET__`, `__AWS_REGION__`, `__PROFILES_S3_PREFIX__`).
- Profiles received from: the Cassandra JFR shipper (`/ingest?format=jfr`), the Java agent (stress jobs, sidecar, Spark, Trino, Presto), and the Alloy eBPF agent (all nodes).
