# Monitoring

## Grafana Dashboards

Grafana is deployed automatically as part of the observability stack (`k8 apply`). It is accessible on port 3000 of the control node.

### Cluster Identification

When running multiple environments side by side, Grafana displays the cluster name in several places to help you identify which environment you're looking at:

- **Browser tab** - Shows the cluster name instead of "Grafana"
- **Dashboard titles** - Each dashboard title is prefixed with the cluster name
- **Sidebar org name** - The organization name in the sidebar shows the cluster name
- **Home dashboard** - The System Overview dashboard is set as the home page instead of the default Grafana welcome page

### Tenant pickers and the current cluster

Every dashboard has a picker for each kind of data it shows: **Metrics**, **Logs** and **Traces**. Each picker lists the cluster's own tenant (the default), every tenant in the shared store by name, and one "all tenants" choice. Change the pickers to read another tenant's tests; every panel, variable, annotation and link on the dashboard follows them, and a link to another dashboard keeps them. Profiles have one datasource only, so there is no profiles picker.

A dashboard with a `cluster` variable opens on the current cluster, so it shows this cluster's data with no selection by hand.  The variable lists every cluster of the tenant the Metrics picker selects.  You can select more than one cluster, or "All".  With the "all tenants" datasource in each picker and "All" in `cluster`, a dashboard shows every cluster of every tenant.  Every place a dashboard shows a cluster names it by its short name: its name and the first 8 characters of its id, for example `test-1a2b3c4d`.  That covers the cluster pickers, legends, panel titles and tables.  The pickers still select the full id, so queries and links read the whole `<name>-<id>`.

### Tests

The **Tests** dashboard (Infrastructure folder) lists every test (cluster) of the tenant the Metrics picker selects, with its start, end and duration: its first and last `up` sample within **Lookback** (default 180 days).  The dashboard opens on the last 24 hours; the list and the **Test** picker still cover the whole **Lookback**.  Torn-down clusters are listed too. Click a cluster for:

- **System Overview** or **Cassandra Overview**, opened on that test's window;
- **Compare with the current cluster**, which opens Cluster Comparison with that test as the baseline and the current cluster as the candidate;
- **Show documents**, which selects the test and shows its documents below the list.

### Comparing two tests

Cluster Comparison, A/B Comparison and System A/B Comparison compare two runs of any lengths: pick them in **Baseline** and **Candidate** (any cluster of the tenant within Lookback; both default to the current cluster). Three rows at the top show:

- **Overlay**: both runs on one time axis, from a common start. The axis covers the longer run.
- **Side by side**: each run on its own time range, at its real times.
- **Summary and documents**: each figure over each run's whole window, the difference in percent, and both runs' documents.

A/B Comparison compares builds within one cluster, so its deltas are per cluster.  To compare two clusters, use Cluster Comparison.

These rows need the dashboard's relative time range (the default, ending now); an absolute range turns their own time ranges off. In the overlay, annotations sit at their real time, so they line up only with a run that did not move.

### Test documents

Attach notes and results to a test as markdown files:

```bash
easy-db-lab report upload results.md notes.md
```

The files go to the test's folder in the account bucket, `reports/<tenant>/<name>-<id>/`, each with an HTML copy, and one `index.html` holds them all, each under its own heading. Only `.md` files named with letters, digits, `.`, `_` and `-` are accepted, and `index.md` is refused.  Each name can occur only one time in a command.  The command names every file it refuses and uploads nothing.  If an upload fails, the command names the failed file and each document it already stored; run the command again. A file with the name of a stored document replaces it. The command uses your own AWS credentials and needs only the workspace, so it works after `down`. `up` writes the index of a new test, which says "No documents yet".

The Tests dashboard and the comparison dashboards show the documents through a read-only web server in the Grafana pod (port 3080 of the control node).  The server answers only `GET` requests for document paths under `/reports/`; it answers 400 for a path with other characters, and it drops the query string.  Pick the tenant folder with **Documents tenant**; it defaults to the cluster's own tenant.

Two `report upload` runs for one test at the same moment can each rebuild the index without the other's document. The document itself is stored; the next upload puts it back in the index.

### System Dashboard

Shows CPU, memory, disk I/O, network I/O, and load average for all cluster nodes via OpenTelemetry metrics.

System Overview and System A/B Comparison have a **Role** picker.  It selects hosts by the role in their name:

| Role | Hosts |
|------|-------|
| db | `db0`, `db1`, ... |
| app | `app0`, `app1`, ... |
| control | `control0` |
| spark | EMR nodes, which EC2 names `ip-...` |

Pick one or more roles to show every host of those roles, with no host selection by hand.  The host pickers list only hosts of the selected roles, and every panel shows only them.  The default is All, which shows every host.  A link from these dashboards to another dashboard keeps the selected roles.

### AWS CloudWatch Overview

A combined dashboard showing S3, EBS, and EC2 metrics via CloudWatch. Available after running `easy-db-lab up`.

**S3 metrics:**

- **Throughput:** BytesDownloaded, BytesUploaded
- **Request Counts:** GetRequests, PutRequests
- **Latency:** FirstByteLatency (p99), TotalRequestLatency (p99)

**EBS volume metrics:**

- **IOPS:** VolumeReadOps, VolumeWriteOps (mirrored read/write chart)
- **Throughput:** VolumeReadBytes, VolumeWriteBytes (mirrored read/write chart)
- **Queue Length:** VolumeQueueLength
- **Burst Balance:** BurstBalance (percentage)

**EC2 status checks:**

- **Status Check Failures:** StatusCheckFailed_Instance, StatusCheckFailed_System (red threshold at >= 1)

Use the dropdowns at the top to select S3 bucket, EC2 instances, and EBS volumes.

**How it works:**

- S3 request metrics are automatically enabled for the cluster's prefix in the account S3 bucket during `easy-db-lab up`
- EBS and EC2 metrics are published automatically by AWS for all instances and volumes
- Grafana queries CloudWatch using the EC2 instance's IAM role (no credentials needed)
- During `easy-db-lab down`, the S3 metrics configuration is automatically removed to stop CloudWatch billing

**Note:** S3 request metrics take approximately 15 minutes to appear in CloudWatch after being enabled. EBS and EC2 metrics are available immediately.

### EMR Overview

Shows Spark/EMR node metrics via OpenTelemetry. Available when an EMR cluster is provisioned. Each EMR node runs an OTel Collector that collects host metrics and receives JVM telemetry from the OTel and Pyroscope Java agents.

**Host Metrics:**

- **CPU Usage:** Per-node CPU utilization percentage
- **Memory Usage:** Used and cached memory per node
- **Disk I/O:** Read/write throughput per node (mirrored chart)
- **Network I/O:** Receive/transmit throughput per node (mirrored chart)
- **Load Average:** 1m and 5m load per node
- **Filesystem Usage:** Root filesystem utilization percentage

**Spark JVM Metrics:**

- **JVM Heap Memory:** Used and committed heap per node/pool
- **GC Duration Rate:** Garbage collection duration rate per collector
- **JVM Threads:** Thread count per node
- **JVM Classes Loaded:** Class count per node

Use the `Hostname` dropdown to filter by specific EMR nodes.

### OpenSearch Overview

Shows OpenSearch domain metrics via CloudWatch. Available when an OpenSearch domain is provisioned.

**Metrics displayed:**

- **Cluster Health:** ClusterStatus (green/yellow/red), FreeStorageSpace
- **CPU / Memory:** CPUUtilization, JVMMemoryPressure
- **Search Performance:** SearchLatency (p99), SearchRate
- **Indexing Performance:** IndexingLatency (p99), IndexingRate
- **HTTP Responses:** 2xx, 3xx, 4xx, 5xx (color-coded)
- **Storage:** ClusterUsedSpace

Use the `Domain` dropdown to select which OpenSearch domain to view.

### Cassandra Overview

A deep-dive into Cassandra cluster health. Shows:

- **Cluster Overview:** Request throughput, errors by status, read and write latency spread across nodes, pending compactions, active tasks by pool
- **Hardware / Operating System:** CPU, load average, memory, disk throughput, network I/O
- **Per-Node Latency:** Read and write latency per node
- **Data Status:** Data size, SSTable count, compaction backlog against completion rate, SSTables per read
- **Cassandra Internals:** Thread pool pending and blocked tasks, dropped messages, hinted handoff
- **JVM / Garbage Collection:** Application throughput, GC time and pause percentiles, heap memory
- **Storage & Capacity:** Live against total disk space per table, storage growth rate per node

The metrics come from the OpenTelemetry Java Agent, which runs inside the Cassandra JVM and reads
Cassandra's own MBeans. It exports over OTLP to the node's OTel collector on port 4318, so no
Prometheus scrape port is involved. One agent serves every Cassandra release, and it needs no
per-release selection: a version installed with `cassandra install --url` or `--branch` reports the
same metrics as a stock release.

Series carry the Prometheus label `job="cassandra"`, and each node also reports a `cassandra_build`
label naming the build it is running. That label is what lets a dashboard compare two versions in
one cluster. See [OpenTelemetry](../reference/opentelemetry.md) for the metric names, the rule file,
and how a node derives its own labels.

If the agent jar or the rule file is missing, Cassandra says so on stderr at startup — check
`journalctl -u cassandra` on the node when a dashboard is empty.

Latency arrives as pre-aggregated percentile gauges read from Cassandra's own `EstimatedHistogram`,
the same reservoir `nodetool proxyhistograms` prints. `histogram_quantile()` does not apply to them,
and they cannot be re-aggregated into a cluster-wide percentile.

## Annotations

Annotations mark a moment on the dashboards' timeline. Use them as A/B config-change markers; for example, drop one before and one after you change a Cassandra setting, so a latency shift lines up with the change that caused it.

Create an annotation with `grafana annotate`:

```bash
# A point marker at the current time
easy-db-lab grafana annotate --text "raised concurrent_writes to 128" --tags config

# A region marker spanning a window
easy-db-lab grafana annotate --text "load test" --tags test --time -30m --time-end now
```

A plain global marker (no `--dashboard` and no `--panel` scope) is automatically tagged `easydblab`, in addition to any `--tags` you pass. Every annotation is also mirrored to Loki as it is created (`source="annotation"`), and the core dashboards read their markers from Loki, so a global marker renders on every core dashboard and stays readable from S3 after the cluster is gone. A scoped marker (`--dashboard` or `--panel`) is not auto-tagged; it renders on its target dashboard. See [Command Reference](../reference/commands.md#grafana-annotate) for all options.

### Backing up annotations

The cluster is ephemeral, but the annotations are worth keeping. Back them up to the tenant's annotations directory in the account bucket (`grafana/annotations/<tenant>/`):

```bash
easy-db-lab grafana backup
```

This backup also runs automatically before teardown. When you run `easy-db-lab down`, the tool mirrors the annotations to Loki and stops the OTel collector, then flushes Loki and Mimir, waits for Tempo to upload its last traces, and backs up the annotations, all at once, before it removes any infrastructure. If any of that fails, `down` removes nothing and never starts a backend again; the report names every signal that is not saved. Pass `--force` to skip these steps and tear down anyway; it lists what it will not save before the confirmation prompt. See [`down`](../reference/commands.md#down) for details.

## Tracing from the CLI

`tracing search` finds this cluster's traces in Tempo without opening Grafana. A trace becomes searchable a second or two after it arrives. A window that starts now or later finds nothing, and the output says so. A wide window on a shared tenant can be slow: Tempo scans every block in it, so narrow it with `--since` or a filter when a search times out.

```bash
# The newest traces of a service in the last hour
easy-db-lab tracing search -s cassandra-easy-stress

# Failing requests, over six hours
easy-db-lab tracing search -s cassandra-easy-stress --errors --since 6h

# One host's traces, slower than 500 ms
easy-db-lab tracing search -s cassandra-easy-stress --host app1 --min-duration 500ms

# A raw TraceQL query, sent unchanged
easy-db-lab tracing search --query '{ resource.service.name = "qa-synthetic" }'
```

Each row shows the trace ID, start, root service and operation, duration, span count, a `!` when the trace holds an error span, and the hosts of up to 3 matched spans. With `--errors` the hosts can belong to other services, because the error span may sit in another service. A `--query` row shows `-` for hosts unless the query ends with `| select(resource.host.name)`. Tempo reports durations in whole milliseconds and leaves them out below 1 ms, so a shorter trace prints `<1ms` (`durationMs` `0` in `--json`). The footer prints a ready `tracing get` command for the first row. An empty result prints the window and exits 0.

`tracing services` lists the services that sent spans in the window, each with its span count and busiest operations, and `tracing search --sort duration` finds the slowest traces. The counts are spans sent, not requests made: a producer may sample its traces (the stress job sends 1% of requests), so a count can be a fraction of the requests made. They come from the collector's span metrics in Mimir: the `+Inf` bucket of the span-duration histogram, the series `tracing aggregate` reads. A series with no sample in the minute before the window started was born inside it and counts by its last value; any other series counts its increase over the window. A series with no sample in that minute (a collector restart, or a producer paused over a minute at the window start) reads as born, so its count also holds spans sent before the window and is too high. Windows under 1m are refused.

`tracing aggregate --service <name>` compares latency across operations (or `--by host`, `route`, `status` and others) from the collector's span metrics in Mimir, with count, rate, error percent, p50, p95, p99 and an exemplar trace ID per group; the footer prints the `tracing get` command for the first row that has an exemplar. Percentiles are estimates from histogram buckets (2ms to 10s), interpolated by Prometheus over the whole window, so they equal `histogram_quantile` over the window's count. The dashboard panels differ: they plot `rate` over `$__rate_interval`, so a panel's quantile at one point covers a short slice, not the window. `>10s` means a percentile fell above the top bucket. The exemplar is the slowest sampled span Mimir holds for the group in the window, not a span of the p99 bucket. Exemplars cover only recent groups at scale: Mimir keeps them in a ring of 100,000 per tenant in ingester memory, so an old window, or one before a Mimir restart, shows `-` in the exemplar column.

`--attr key=value` sends an integer, a decimal, `true` or `false` unquoted, and anything else as a string. A string attribute that holds `42` needs `--query`. See [Commands](../reference/commands.md#tracing-commands) for every option and the JSON output.

`tracing get <trace-id>` prints one trace as a span tree, to see why it was slow. Use the ID and window from the footer of a search, which prints the whole command. Siblings with the same service and operation fold into one line with their count, p50 and max, so a fan-out of 240 reads is one line. `--critical-path` keeps only the spans that set the trace's end, `--min-duration` and `--depth` hide short spans and deep levels and say how many they hid, and `--attributes` adds each span's attributes. The output stops at 200 lines unless `--max-lines` says otherwise, and says so. A trace Tempo holds with no span in the window says it exists but has no span there; a trace Tempo does not hold is not found. Widen the window with `--since` or `--start` for either.

```bash
easy-db-lab tracing get 0af7651916cd43dd8448eb211c80319c --since 6h
easy-db-lab tracing get 0af7651916cd43dd8448eb211c80319c --critical-path
```

## Where observability data is stored

Every cluster belongs to an observability **tenant**, chosen at `init --tenant <name>` (default `default`) and fixed for the life of the cluster. Clusters that share a tenant share one store: their metrics, logs, traces, profiles and annotations sit side by side and can be read together.

All of a cluster's observability data lands in the account bucket. Each backend has its own root at the top level of the bucket, named for the tool whose file format it holds:

| Location | What | Written by |
|----------|------|------------|
| `tempo/<tenant>/` | Tempo blocks | Tempo, while the cluster runs |
| `pyroscope/` | Pyroscope v2 segments and blocks | the Pyroscope server, while the cluster runs |
| `mimir/<tenant>/` | Mimir blocks | Mimir, while the cluster runs, and its flush at `down` |
| `loki/` | Loki chunks (under the tenant) and TSDB index (under `index/`) | Loki, while the cluster runs, and its flush at `down` |
| `grafana/annotations/<tenant>/<yyyyMMdd-HHmmss>_<name>-<clusterId>.json` | Grafana annotations | `grafana backup`, and `down` |
| `reports/<tenant>/<name>-<id>/` | Test documents: your `.md` files, an HTML copy of each, and `index.html` | `report upload`, and `up` (the index) |

An annotations backup never overwrites another: when one of the same cluster already exists under that second's name (a `grafana backup` just before `down`, say), the new one takes the next free second.

Cluster configuration stays under `clusters/<name>-<id>/config/`. The observability stack writes nothing to the per-cluster data bucket. `easy-db-lab status` shows the tenant and every location.

**Native multi-tenancy.** Mimir, Loki, Tempo and Pyroscope run with multi-tenancy on; the tenant is their tenant ID. Every writer sends it in the `X-Scope-OrgID` header — the OTel collector's metrics, logs and trace exporters, Tempo's metrics generator, the Alloy eBPF profiler, the Pyroscope Java agent (stress jobs, the Cassandra sidecar, EMR Spark, the Trino and Presto kits) and the Cassandra JFR shipper — on redirected clusters too. Every Grafana datasource sends it on every query, so a query from the cluster's Grafana returns its tenant's data. A query that sends no tenant, such as one made directly against a backend's HTTP API, reads nothing; add `-H 'X-Scope-OrgID: <tenant>'`. Pyroscope's own UI on port 4040 asks for the tenant once per browser; see [Profiling](profiling.md#pyroscope-ui).

**Nothing is deleted automatically.** No S3 lifecycle, expiry or retention rule is set on any bucket, and `down` deletes no data. The cluster's IAM role is denied deletes under `grafana/` and `reports/`. The compacted roots `mimir/`, `loki/` and `tempo/` are left out, because the [account compactor](compactor.md) runs on the cluster with that role and removes the sources it merged; `pyroscope/` is left out because Pyroscope's own compaction does the same. Compaction loses nothing. Tempo also keeps every block for 100 years (`block_retention: 876000h`), as a second guard. Mimir runs no compactor and no retention. Loki's compactor is idle, its retention is off and its delete API is not served. Tempo runs with compaction — which is also what runs retention in Tempo 3 — turned off for every tenant, so no block is ever deleted. Pyroscope runs pure v2 storage with the metastore's retention cleanup off and no retention period; its v2 compaction merges this cluster's segments into blocks, which keeps their data.

**Uploads within minutes.** Each backend uploads while the cluster runs, so other clusters in the tenant can read the data: a metric sample is in `mimir/` in about 2 minutes, a span in `tempo/` in about 2 minutes, and a log line of a stream that keeps writing in `loki/` in about an hour, with its index file at Loki's next 15-minute index rotation. Profiles are in `pyroscope/` as soon as Pyroscope accepts them.

**Durability across restarts.** Tempo cuts a block at most every minute and uploads it while the cluster runs. Both of its write-ahead logs live on the control node's disk (`/mnt/db1/tempo`), so a restart of the Tempo pod does not lose spans it received but has not yet uploaded. Tempo acknowledges a push while the spans are still in memory and writes them to the WAL about 2 seconds later (10 seconds at most for a trace that is still receiving spans). A graceful restart writes every in-memory trace to the WAL first and loses nothing. A Tempo process killed outright loses only the spans from those last 2 seconds. The WAL is not fsynced, so a crash of the control node itself can also lose WAL data the operating system had not yet written to disk. Tempo keeps every span it receives: its per-tenant limits on live traces and trace size are off, and its ingestion rate limit is 1 GB/s, so a stress load is not thinned out there. The stress job itself traces only 1% of its requests, so request rates for `cassandra-easy-stress` on the Trace RED and Tempo dashboards show 1% of the real rate. It also stores every attribute value in full: the distributor's `max_attribute_bytes` is 0, where Tempo's default of 2048 bytes would truncate long values such as `process.command_line`. Any span Tempo does drop is counted in `tempo_discarded_spans_total`. Tempo's memory is bounded without dropping spans. It holds at most 500 MB of live traces. Past that, a push waits until traces have been written to the WAL, and the collector retries the push from its queue. Its Go memory limit is 80% of its 6 GiB container limit. When senders offer more spans than Tempo can write (about 80,000 spans a second on the default control node), Tempo slows them down and stays under its limit. The backlog then waits in the senders' in-memory queues. Each queue is bounded by bytes (256 MiB for traces on a node collector), so the collector stays inside its 4 GiB memory limit; once a queue is full, new spans are refused and counted in `otelcol_exporter_enqueue_failed_spans_total`, and the queued spans are kept. The Tempo dashboard shows these as "Push Stall Time", "Live Trace Bytes" and "Spans Lost Sending to Tempo (collector)". The Pyroscope metastore index lives on `/mnt/db1/pyroscope`, so profiles written before a Pyroscope restart are still returned after it.

**Known limit: Pyroscope after teardown.** Pyroscope v2 finds blocks only through the cluster's local metastore index and cannot rebuild it from S3. After `down`, the profiles stay in `pyroscope/` but cannot be queried without that index, which `down` does not save.

**Trace lookups by ID.** Every lookup the tool makes carries a time range: `tracing get` sends its window, and Grafana's Tempo datasources send the panel's time range widened by an hour on each side (`jsonData.traceQuery`), so a trace that started up to an hour before the range, or ended up to an hour after it, is still found. Tempo then reads only the blocks that overlap the range. A lookup with no time range (for example `GET /api/traces/<id>` by hand) reads every Tempo block of the tenant, one job per block, and the tenant keeps the blocks of every cluster that ever wrote to it. Tempo's querier queues those jobs before it runs them; its queue holds 1,000,000 jobs (`storage.trace.pool.queue_depth`; Tempo's default of 20,000 refused about one lookup in three with a 500 `queue doesn't have room for N jobs` on a tenant of about 30,000 blocks). A lookup may run for 2 minutes (`querier.trace_by_id.query_timeout`; the default 10 s was nearly reached at 30,000 blocks, which took about 9.5 s). A lookup's time grows with the tenant's block count, which the [account compactor](compactor.md) keeps down; passing `start` and `end` reads only the blocks in that window.

**Restarts.** `up` and `grafana update-config` restart an observability workload only when its configuration changed: each workload's pod template carries a hash of the pod template itself (image, probes, environment, volumes) and of the ConfigMaps it reads. A dashboard edit no longer restarts Tempo or Pyroscope. Both commands print, for each workload, whether its configuration changed (and it is rolling) or is unchanged (and it is left running). A new image or probe counts as a change, because Kubernetes rolls the workload for it.

**Versions.** Tempo 3.0.3, Pyroscope 2.3.1, Grafana 13.2.2 with image renderer v5.12.4, Alloy v1.20.0, Beyla 3.36.0, Mimir 3.2.1, Loki 3.7.8, the OpenTelemetry collector 0.161.0 (cluster, stress-job sidecar and EMR), and Fluent Bit 5.1.2. No observability image runs `latest`. The collector also scrapes its own telemetry (`:8888`, job `otel-collector`), so exporter send failures are visible in Mimir. In local mode it also scrapes the Mimir (`:9009`, job `mimir`), Loki (`:3100`, job `loki`), Tempo (`:3200`, job `tempo`) and Pyroscope (`:4040`, job `pyroscope`) servers' own metrics. Only the collector on the node running each server scrapes it, so each job has one target, and `instance` is the server's pod name. A redirect cluster runs none of these servers and renders none of these jobs.

## eBPF Observability

The cluster deploys eBPF-based agents on all nodes for deep system observability:

### Beyla (L7 Network Metrics)

Grafana Beyla uses eBPF to automatically instrument network traffic and provide RED metrics (Rate, Errors, Duration) for:

- **Cassandra** CQL protocol (port 9042) and inter-node communication (port 7000)
- **ClickHouse** HTTP (port 8123) and native (port 9000) protocols

Metrics are scraped by the OTel collector and stored in Mimir.

Beyla observes from outside the process only: its Java agent injection is turned off (`javaagent.enabled: false`), so it never attaches an agent to the database JVM.

### ebpf_exporter (Low-Level Metrics)

Cloudflare's ebpf_exporter provides kernel-level metrics via eBPF:

- **TCP retransmits** — count of retransmitted TCP segments
- **Block I/O latency** — histogram of block device I/O operation latency
- **VFS latency** — histogram of filesystem read/write operation latency

These metrics are scraped by the OTel collector and stored in Mimir.

## kube-state-metrics

kube-state-metrics runs on the control node of every cluster and exposes the state of Kubernetes objects as Prometheus metrics:

- **Pods** — `kube_pod_status_phase`, `kube_pod_container_status_restarts_total`, `kube_pod_container_status_waiting_reason`
- **Workloads** — `kube_deployment_status_replicas_available`, `kube_daemonset_status_number_ready`, `kube_statefulset_status_replicas_ready`, `kube_job_status_succeeded`
- **Nodes and storage** — `kube_node_status_condition`, `kube_persistentvolumeclaim_status_phase`

The OTel collector scrapes it once, through pod discovery on the control node, so each series appears one time. The metrics carry the `cluster` label like every other scrape.

## etcd metrics

The K3s server keeps its state in embedded etcd, and its metrics listener (port 2381 on the control node, plain HTTP, enabled by `etcd-expose-metrics` in the K3s datastore drop-in; that setting also binds it on the node's private IP, reachable only inside the VPC) is scraped into Mimir as job `k3s-etcd` with the usual `cluster` label. The collector on the control node scrapes it, found by node discovery on the `node-role.kubernetes.io/etcd=true` label, so each series appears once and no other node reports the job down. The **K3s Control Plane** dashboard (Infrastructure folder) shows backend commit latency, WAL fsync latency, the database size against the 8 GiB quota, leader changes and failed proposals: the first signals of a control-plane stall on a large cluster.

## Cilium metrics

On a Cilium cluster (the default CNI), the OTel collector also scrapes the Cilium agent (`localhost:9962` on every node), Hubble (`localhost:9965` on every node), and the Cilium operator (port 9963 on the node that runs it). A Flannel cluster has none of these jobs. See [Pod Networking (CNI)](networking.md) for the job definitions, the Hubble UI NodePort, and `platform cni`.

See [Profiling](profiling.md) for continuous profiling with Pyroscope.

## Redirecting Telemetry to an External Stack

By default each cluster stands up its own local observability backends on the control node: Mimir, Loki, Tempo, the Pyroscope server, and Grafana.  Redirect mode ships all telemetry to an external observability stack instead.  A redirect cluster stands up no local backends and no local Grafana.

Redirect mode is useful when you run several clusters and want one place to view them all.  A common case is a second data center that reports into the first data center's stack.

### Enabling Redirect Mode

Set the redirect target once, at `init`, with `--redirect-telemetry <host>`:

```bash
easy-db-lab init --redirect-telemetry 10.0.0.9 --up
```

`<host>` is the hostname or IP of the external stack.  The tool derives the four signal endpoints from that host and the known stack ports:

- Metrics: `http://<host>:9009/api/v1/push` (Mimir remote write)
- Logs: `http://<host>:3100/otlp` (Loki OTLP ingest)
- Traces: `<host>:4320` (Tempo OTLP gRPC receiver)
- Profiles: `http://<host>:4040` (Pyroscope ingest)

The traces endpoint uses the OTLP receiver port 4320, not Tempo's query port 3200.

```admonish info
Redirect mode is a life-of-cluster choice made at `init`.  All four signals move together; you cannot redirect one signal and keep the rest local.  You cannot switch a running cluster between local and redirect mode.
```

### Overriding Individual Endpoints

If the external stack does not use the easy-db-lab port layout, override any signal.  An override wins over the derived value; the other signals still derive from the base host.

```bash
easy-db-lab init --redirect-telemetry 10.0.0.9 \
  --redirect-metrics-endpoint http://metrics.example.com:9009/api/v1/push \
  --redirect-traces-endpoint tempo.example.com:4320 \
  --up
```

The four override options are `--redirect-metrics-endpoint`, `--redirect-logs-endpoint`, `--redirect-traces-endpoint`, and `--redirect-profiles-endpoint`.

### Origin Identity

Every signal carries the source cluster's name as its origin identifier.  Metrics and traces carry a `cluster` label; logs carry a `cluster` field; profiles carry a `cluster` label.  Use that identifier to tell one cluster's telemetry from another on the shared stack.

### Commands That Need the Local Stack

A redirect cluster has no local backends or Grafana to act on.  These commands refuse to run on a redirect cluster and tell you why:

- `grafana update-config`
- `logs query`

`down` also skips its pre-teardown save (annotation mirror, collector stop, flushes, Tempo drain and annotations backup) on a redirect cluster.

Run these commands against the external stack instead.  Kit dashboards are not installed on a redirect cluster; the dashboards live on the external stack's Grafana.

### Validation

The tool validates the four endpoints for well-formedness at `init` and again at the start of `up`, before it creates any AWS resource.  If a signal endpoint is missing or malformed, the tool names the offending signal and stops without standing anything up.  Validation checks structure only; it does not probe the external stack for reachability.  An unreachable but well-formed endpoint surfaces later as a collector send failure.
