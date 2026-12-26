# Profile Types, Configuration and Data Flow

The profile types each profiler produces, how each is configured, and how profiles reach Pyroscope. For the guide to profiling, see [Profiling](profiling.md).

## Profile types

### Cassandra (runtime async-profiler)

Which types are populated depends on the session that is running, since one session runs at a time.

| Profile | Produced by | Description |
|---------|-------------|-------------|
| `process_cpu` | `-e cpu` | CPU time spent in each method |
| `memory` | `--alloc <n>` | Allocation by method. `<n>` is a sampling interval in bytes, not a size filter — setting it below a thread's natural TLAB forces extra slow-path refills |
| `mutex` | `--lock <t>` | Lock contention |
| `wall` | `-e wall` | Wall-clock time, for finding I/O and blocking. Own session only |

Thread identity is **not** available through this path; use `flamegraph -- --threads` (see above).

### Java agent (stress jobs, Presto, Spark, sidecar)

| Profile | Description |
|---------|-------------|
| `cpu` | CPU time spent in each method |
| `alloc` | Memory allocation by method |
| `lock` | Lock contention |

When Pyroscope is down or restarting, the Java agent keeps its snapshots and retries the upload without a limit. It holds up to 360 snapshots, about an hour; past that it drops the oldest. The queue is in the profiled JVM's heap. Measured on a real cluster with cassandra-easy-stress under load, each queued snapshot holds about 0.17 MB of live heap, so a full queue is about 62 MB. That is one workload: a synthetic load built for many distinct stacks and heavy allocation measured 5 to 15 MB a snapshot, so a JVM like that with a small heap can run short of memory if Pyroscope stays down for most of an hour. The agent drops a snapshot that Pyroscope answers with a 4xx other than 429, and Pyroscope answers 422 to every push while it shuts down, so the server's configuration turns off the fixed waits that kept it in that state for 30 seconds after SIGTERM (the metastore's and segment writer's `min_ready_duration`, and usage reporting). It now exits within seconds, and the agent retries the refused connection. Profiles sent while Pyroscope stops can still be refused and dropped, and that loss is accepted. A restarted server also reads its segment writer's ring tokens from its data directory. Without them it rejoins its ring with no tokens and refuses every push (422) for about 5.5 seconds after it starts, and the agent drops each refused push. With the tokens kept, a push in the first few milliseconds after the port opens can still be refused, because Pyroscope opens its port just before it reads them; at most that one snapshot is lost. The database nodes' JFR shipper (`edl-profiling-reconcile`) keeps a chunk that Pyroscope answers with 429, or with a 422 saying it is shutting down or starting, and sends it on a later pass, so a Pyroscope restart loses none of its chunks.

### eBPF agent (all processes)

| Profile | Description |
|---------|-------------|
| `process_cpu` | CPU usage by process, including kernel frames |

The eBPF agent profiles **all processes** on every node, including ClickHouse and other kit databases (TiDB, TiKV, PD). Since these are written in C++/Go, only CPU profiles are available.

Processes running inside Kubernetes pods are attributed to their pod: they carry `namespace`, `pod`, `container`, and a `service_name` derived as `<namespace>/<container>` (for example `tidb-cluster/tikv`). Host processes that don't run in a pod are still profiled, just without pod labels. They are named by process: Cassandra is `cassandra`, and any other host process takes its executable's base name (for example `clickhouse-server`).  A host process whose executable path cannot be read has no name and appears as `unspecified`. A pod labelled `easydblab/profile-service` takes that label's value as its `service_name`.  A kit that patches its deployment with that label (`edl_patch_pyroscope`) rolls the pods once; until the patch has run, the install holds its pods back, so no profile appears under `default/<container>`.

The eBPF agent has no queue. Each 15-second profile must reach Pyroscope within that interval, so the eBPF profiles of a Pyroscope outage longer than about 15 seconds are lost. Issue #1206 tracks closing that gap.

## Stress job profiling

Stress jobs are automatically profiled via the Pyroscope Java agent. No configuration is needed — when you start a stress job, the agent is mounted from the host node and configured to send profiles to the Pyroscope server. Profiles appear under `service_name=cassandra-easy-stress` with `cluster`, `job_name`, `hostname` (the node the pod runs on) and `profiler=asprof` labels.

## Configuration

### Cassandra runtime profiling

| Location | Purpose |
|---|---|
| `/etc/easy-db-lab/profiling.json` | Desired state, written atomically by the CLI, read by the reconciler each pass |
| `/mnt/db1/cassandra/profiles/` | JFR chunks, plus `effective-state.json` and `metrics.prom` (the textfile is a convenience when you are already on the node; the counters that reach Grafana are pushed to the node's OTel collector) |
| `/usr/local/bin/edl-profiling-reconcile` | The reconciler |
| `/usr/local/bin/cassandra-ready` | The readiness gate. Exits 0 once the database is safe to signal, and prints a reason code saying which answer it gave: `listening` (something is listening on port 9042 — the normal path), `uptime` (nothing is listening but the process has been up ten minutes, which covers a native transport deliberately turned off), `starting`, or `no-process`. It reads the socket table with `ss`, never a connection to an assumed address — the native transport binds to `rpc_address`, the node's private IP, so a loopback connect answers "closed" on every healthy node. Run it by hand as `cassandra-ready $(cassandra-pid)`. |
| `edl-profiling-reconcile.timer` | systemd timer, 60s interval, runs as the `cassandra` user |

You should not need to edit these by hand; `cassandra profile start`/`stop` own the desired-state document, and stopping is recorded as an explicit disabled state rather than by deleting the file.

```admonish danger title="Do not add PrivateTmp to cassandra.service"
Attaching depends on async-profiler's `jattach` finding the HotSpot attach socket by falling back
to `/tmp`. Adding `PrivateTmp=yes` or `RootDirectory=` to `cassandra.service`, or setting
`-Djava.io.tmpdir`, silently breaks attach. There is a comment in the unit file recording this.
```

### eBPF agent

The eBPF profiler runs as a privileged Grafana Alloy DaemonSet (`pyroscope-ebpf`) and profiles all processes on each node. Configuration is in the `pyroscope-ebpf-config` ConfigMap (Alloy River format). It uses `discovery.kubernetes` to discover the pods on each node, `discovery.process` (joined to those pods by container id) to discover host processes, and `pyroscope.ebpf` to collect CPU profiles. The DaemonSet runs under the `pyroscope-ebpf` ServiceAccount, whose ClusterRole grants read access to pods so samples can be attributed to a pod/container/service_name.

### Pyroscope server

The Pyroscope server (2.3.1) runs on the control node with pure v2 storage in the account bucket under `s3://<account-bucket>/pyroscope/`, and native multi-tenancy. Nothing is deleted by age: the metastore's retention cleanup is off and there is no retention period. Its metastore index lives on the control node at `/mnt/db1/pyroscope`, so profiles stay queryable across a Pyroscope restart. Pyroscope accepts a push only after its segment is in S3, so `down` needs no flush for profiles and reports that. After `down` the profiles stay in S3, but v2 cannot find them without the cluster's index (see [Where observability data is stored](monitoring.md#where-observability-data-is-stored)). Configuration is in the `pyroscope-config` ConfigMap.

## Data flow

Cassandra is the one path where nothing is injected into the JVM at startup and nothing pushes from inside the process — the reconciler on each node reads finished chunks off disk and uploads them.

```
Cassandra JVM
    │ (async-profiler attached at runtime, writes JFR chunks)
    ▼
/mnt/db1/cassandra/profiles/*.jfr
    │ (edl-profiling-reconcile.timer, every 60s: ship completed chunks, prune)
    ├──────────────► Pyroscope Server (:4040) ──┐
    │                                            │
    └──(fetch / flamegraph)──► your workspace    │
                                                 │
Stress Jobs   ──(Java agent)────────────────────►│
Presto JVMs   ──(Java agent)────────────────────►│
Spark JVMs    ──(Java agent)────────────────────►│
All Processes ──(eBPF agent)────────────────────►│
                                                 │
                                                 ▼
                                            S3 storage
                                          Grafana (:3000)
                                     Pyroscope datasource
                                    + Profiling dashboard
```
