---
name: profiling
description: Read this cluster's profiles from the command line
---
# Profiling

Read the profiles Pyroscope holds for this cluster. Run from the workspace dir, after `up`. The window is the last hour unless you give `--since`, or `--start` and `--end`.

Which services send profiles:
1. `easy-db-lab profiling services` — each service with profiles in the window, its hosts, its profilers and its profile types.
2. `easy-db-lab profiling services --host db0` — only the services that sent from that host.
3. `easy-db-lab profiling services --since 6h --json` — every host and every native profile type, as one JSON object (`profiling.services.v1`).

Notes:
- Two profilers send profiles. The eBPF profiler (`ebpf`) profiles every process on every node; a host process is named by its process (`cassandra`, `clickhouse-server`), and a pod process by its pod label or `<namespace>/<container>`.
- async-profiler (`asprof`) sends the database's profiles as `cassandra` only while `easy-db-lab cassandra profile start` runs on the hosts it names. Presto and Trino send through the Java agent, which also uses `asprof`.
- A managed OpenSearch domain sends no profiles.
- An empty window prints which of these sources can send, and exits 0. A window that starts now or later finds nothing.
- Every type in the `TYPES` column passes to a later command's `--type`.
- Time points (`--start`, `--end`): `now`, `-30m`, `+1h`, an ISO-8601 instant, a local date-time, `HH:mm`, or epoch milliseconds.
- A backend failure exits non-zero and names Pyroscope. A redirect cluster has no local Pyroscope, so the command refuses there.

Related: `observability`, `cassandra`.
