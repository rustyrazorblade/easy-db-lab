# Logs (Loki)

Grafana Loki stores the logs from every node in the cluster. It runs on the control node and writes its chunks and index to the account bucket, so a cluster's logs outlive the cluster and can be read from any later cluster in the same tenant.

## How logs get there

The OpenTelemetry Collector runs on every node and reads:

| Source | Path | `source` label |
|--------|------|----------------|
| Cassandra JVM GC log | `/mnt/db1/cassandra/logs/gc.log*` | `cassandra-gc` |
| System logs | `/var/log/**/*.log`, `/var/log/messages`, `/var/log/syslog` | `system` |
| Tools run with `exec run` | `/var/log/easydblab/tools/*.log` | `tool-runner` |
| Pod stdout and stderr (including ClickHouse) | `/var/log/pods/**` | none |

Fluent Bit reads the systemd journal on every node and forwards it to the collector with `source="journald"`. OTLP logs (the OpenTelemetry Java agent, Spark jobs) arrive at the collector directly.

Cassandra's application logs (`system.log`, `debug.log`) reach Loki only over OTLP, from the OpenTelemetry Java agent in the Cassandra JVM. They carry `service_name="cassandra"` and no `source` label, and are stored once. The collector tails only the JVM GC log from disk, because the JVM writes it directly and the agent never sees it.

The collector sends everything to Loki's OTLP endpoint, `http://loki.default.svc.cluster.local:3100/otlp`, with the cluster's tenant in the `X-Scope-OrgID` header.

### When Loki restarts or is down

A Loki restart or outage of up to 30 minutes loses no log line. While Loki cannot take a write, each collector keeps the batches in an in-memory queue (256 MiB) and retries without a time limit; when Loki is back, it sends them. The limit is Loki's out-of-order window (see [Configuration](#configuration)): after 30 minutes, the oldest held lines are more than 30 minutes behind the newest line of their stream and Loki refuses them.

The collector reaches Loki through its Service, which sends traffic to Loki only once it answers `/ready`. A Loki that is starting is therefore a connection error to the collector, which it retries. The queue is in memory: a collector that restarts while Loki is down loses what it held. `otelcol_exporter_queue_size{exporter="otlp_http/logs"}` in Mimir shows a backlog.

## Labels

Four resource attributes become stream labels. Loki adds `service_name`, and for pod logs the Kubernetes labels (`k8s_namespace_name`, `k8s_pod_name`, `k8s_container_name`):

| Label | Value |
|-------|-------|
| `cluster` | `<name>-<clusterId>`; every stream carries it |
| `host_name` | the node (`db0`, `app0`, `control0`) |
| `node_role` | `db`, `app` or `control` |
| `source` | see the table above |
| `service_name` | the OTel service name; `unknown_service` when the sender sets none |

Every other attribute (the systemd unit, the log file, the trace and span ids, the severity) is stored as structured metadata. LogQL reads it with a label filter after the selector, such as `| systemd_unit="docker.service"`.

## Configuration

Loki 3.7.8 runs as one process (`target: all`) on the control node:

- **Ports**: 3100 (HTTP), 9098 (gRPC)
- **Local data**: `/mnt/db1/loki` on the control node (write-ahead log, open chunks and the index not yet shipped)
- **Object storage**: `s3://<account-bucket>/loki/`; chunks sit under the tenant, the TSDB index under `index/`
- **Tenancy**: native multi-tenancy; the tenant is the cluster's observability tenant

Loki flushes a chunk to S3 once it spans an hour, so a stream that keeps writing reaches S3 within about an hour. A chunk that gets no new line for 5 minutes is also flushed, so a stream that goes quiet writes more, smaller chunk objects; the account compactor merges the index, not chunks. Its index uploads on Loki's own 15-minute rotation, and Loki re-reads the other clusters' index from S3 every minute. A line from another cluster in the tenant becomes readable here once its index file is in S3.

**Out-of-order window.** Loki rejects a line that is more than 30 minutes older than the newest line of its stream (half of the 1-hour chunk age). The window is wide so that a slow Loki restart does not drop logs. A line replayed or backdated by more than 30 minutes on a stream that is still writing is refused. The annotation mirror is not affected: each annotation is a stream of its own.

**Nothing in the cluster deletes a chunk or an index file.** The cluster's Loki compactor is idle, retention is off, and the delete API is not served. The [account compactor](compactor.md) merges each day's index files into one, with retention off, and removes the sources only after the merged file is written. Every log line stays in S3 until you delete it yourself.

Every cluster's Loki reads every tenant's chunks and index from the shared store; nothing about this changes with the account compactor.

## Querying logs

### The CLI

`easy-db-lab logs query` reads this cluster's logs:

```bash
# The last hour
easy-db-lab logs query

# By source, host or systemd unit (`cassandra` is the application log, `cassandra-gc` the JVM GC log)
easy-db-lab logs query --source cassandra --host db0
easy-db-lab logs query --source cassandra-gc --host db0
easy-db-lab logs query --source journald --unit docker.service

# Lines containing text
easy-db-lab logs query --grep "OutOfMemory"

# Time range and limit
easy-db-lab logs query --since 30m --limit 500

# An exact window
easy-db-lab logs query --start -30m --end -10m

# A raw LogQL query, sent unchanged
easy-db-lab logs query -q '{service_name="cassandra"} |= "Exception"'
```

| Option | Description | Default |
|--------|-------------|---------|
| `--source`, `-s` | Log source: `cassandra` (application logs, selects `service_name="cassandra"`), `cassandra-gc` (JVM GC log), `journald`, `system`, `tool-runner`, `emr` | All sources |
| `--host`, `-H` | Hostname (`db0`, `app0`, `control0`) | All hosts |
| `--unit` | systemd unit | All units |
| `--since` | Time range (`1h`, `30m`, `1d`); not with `--start` | `1h` |
| `--start` | Window start (`-30m`, an ISO-8601 instant, `HH:mm`, epoch milliseconds) | None |
| `--end` | Window end | now |
| `--limit`, `-n` | Most lines to return | 100 |
| `--grep`, `-g` | Only lines containing this text | None |
| `--query`, `-q` | Raw LogQL query | None |

Every option but `--query` is scoped to this cluster. A raw query is sent as written, so it reads every cluster in the tenant unless it names a `cluster`.

### Grafana

The **Loki** datasource (uid `loki`) sends the cluster's own tenant on every query. Grafana also has one logs datasource per tenant in the shared store, **Loki (&lt;tenant&gt;)** (uid `loki-<tenant>`), and one for all of them, **Loki (all tenants)** (uid `loki--all`). Each links a trace ID to the Tempo datasource of the same tenant view. See [the Mimir page](mimir.md#grafana) for how the tenants are found. Dashboards reach them through their **Logs** picker, which opens on **Loki**; the annotation markers follow it too.

The **Log Investigation** dashboard (Dashboards → Log Investigation) filters by:

| Filter | Description |
|--------|-------------|
| Cluster | One cluster, or all of them in the tenant |
| Service | The `service_name` label |
| Source | The `source` label |
| Severity | Log severity |
| Search | Free text |
| Filters | Ad-hoc `label = value` filters |

For anything else, open **Explore**, choose the **Loki** datasource, and write LogQL:

```
{cluster="<name>-<clusterId>", service_name="cassandra"} |= "Exception"
{cluster=~".+", host_name="db0"} | systemd_unit="cassandra.service"
sum by (source) (count_over_time({cluster="<name>-<clusterId>"}[5m]))
```

A LogQL selector needs at least one matcher that cannot match an empty value, which is why "all clusters" is written `cluster=~".+"`. See the [LogQL documentation](https://grafana.com/docs/loki/latest/query/).

A trace in Tempo links to its logs through the `trace_id`.

### HTTP API

A query that carries no tenant reads nothing, so always send `X-Scope-OrgID`:

```bash
source env.sh
with-proxy curl -G -H 'X-Scope-OrgID: <tenant>' \
  --data-urlencode 'query={service_name="cassandra"}' \
  "http://control0:3100/loki/api/v1/query_range"
```

## Annotations

Every Grafana annotation is also written to Loki as its own stream (`source="annotation"`, with the `cluster` label and an `annotation_id`), so the annotations stay readable from S3 after the cluster and its Grafana are gone. The core dashboards read them back from Loki. Loki accepts entries only from the last 8760 hours to 24 hours ahead, so an annotation outside that window is not mirrored; the tool warns with its id, and the annotation stays in Grafana's JSON backup.

## Teardown

`down` flushes Loki before it removes anything, at the same time as it saves the other signals: it stops the ingester, which answers only once every open chunk is in S3, then scales Loki to 0 and waits for the pod to go, which builds and uploads its index. It checks nothing else. The logs are recorded as saved the moment this succeeds, so a later `down` skips them. If a step fails, `down` removes nothing and Loki stays as that step left it: it is never started again, and the report names the step, each backend's state, and `down --force`. See [`down`](../reference/commands.md#down).

## Troubleshooting

### No logs appearing

1. Check that Loki is running and ready:
   ```bash
   kubectl get pods -l app.kubernetes.io/name=loki
   kubectl logs -l app.kubernetes.io/name=loki
   ```

2. Check that the collector is sending. A growing `otelcol_exporter_queue_size{exporter="otlp_http/logs"}` in Mimir means the collector is holding lines it cannot deliver yet; a rising `otelcol_exporter_send_failed_log_records_total` means lines were dropped. Both show in the collector's log:
   ```bash
   kubectl logs -l app.kubernetes.io/name=otel-collector
   ```

3. Check that the `cluster-config` ConfigMap carries the tenant:
   ```bash
   kubectl get configmap cluster-config -o yaml
   ```

### Connection errors from `logs query`

`logs query` reaches Loki through the cluster's SOCKS proxy, which it starts when needed. Check that the cluster is up (`easy-db-lab status`) and that the control node answers (`ssh control0 hostname`).

### Old lines appear late

A log line that reaches Loki more than about 90 minutes after its timestamp can take about 5 minutes to appear in queries. This happens after a long Loki outage, or when a node's clock is far behind.

Loki's querier asks the ingester only for about the last 1h29m. Older lines come from S3, and a chunk that is not full is written to S3 after it has been idle for 5 minutes. Until then the line is stored but not returned.

Annotations are not affected. The tool flushes Loki after it mirrors an annotation older than an hour, so the annotation is queryable when the command returns.
