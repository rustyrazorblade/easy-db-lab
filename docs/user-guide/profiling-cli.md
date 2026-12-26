# Reading Profiles from the CLI

The `profiling` commands read this cluster's profiles from Pyroscope without opening Grafana. They read only Pyroscope's query API on the control node. They never read async-profiler output on the nodes. Run them from the workspace directory, after `up`.

## Which services send profiles

```bash
# Every service with profiles in the last hour
easy-db-lab profiling services

# One host, over six hours
easy-db-lab profiling services --host db0 --since 6h

# Every host and native profile type, as JSON
easy-db-lab profiling services --json
```

Each row shows the service name, its hosts (at most 5, then `+N`), its profilers and its profile types. The types in the `TYPES` column are the short names `cpu`, `alloc`, `lock` and `wall`, so each one is valid for the `--type` option of later `profiling` commands.

## Who sends profiles

Two profilers send profiles, and the `PROFILERS` column names them:

- `ebpf`: the Alloy eBPF profiler profiles every process on every node. A host process is named by its process, for example `cassandra` or `clickhouse-server`. A pod process is named by its pod label or `<namespace>/<container>`.
- `asprof`: async-profiler. The database sends as `cassandra` through async-profiler only while `easy-db-lab cassandra profile start` runs on the hosts it names. Presto and Trino send through the Java agent, which also labels its profiles `asprof`.

A managed OpenSearch domain sends no profiles.

An empty window prints `No service sent profiles between <start> and <end>.` and the list of sources above, and exits 0. A window that starts now or later finds nothing.

## Windows

The window is the last hour. Change it with `--since`, or with `--start` and `--end`. A time point is `now`, `-30m`, `+1h`, an ISO-8601 instant, a local date-time, `HH:mm`, or epoch milliseconds. Pyroscope's query limits are off, so a window of days works. See [Pyroscope Configuration](../reference/pyroscope-configuration.md).

## Failures

A backend failure names Pyroscope and exits non-zero: unreachable, timed out, an error status, or a response the CLI cannot read. A redirect cluster has no local Pyroscope, so the command refuses there.

See [Profiling Commands](../reference/profiling-commands.md) for every option and the JSON schema.
