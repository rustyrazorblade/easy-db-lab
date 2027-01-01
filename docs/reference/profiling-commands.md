# Profiling Commands

Commands that read this cluster's profiles from Pyroscope. They need a cluster set up with `up`, run through the SOCKS tunnel, and refuse a redirect cluster, which has no local Pyroscope. They read only Pyroscope's query API. See [Reading profiles from the CLI](../user-guide/profiling-cli.md).

## profiling services

List the services that sent profiles in a window.

```bash
easy-db-lab profiling services [options]
```

| Option | Description | Default |
|--------|-------------|---------|
| `--host` | Only services that sent from this host | All hosts |
| `--json` | Print the `profiling.services.v1` JSON | Off |
| `--since` | Window length; not with `--start` | `1h` |
| `--start` | Window start, a time point (`now`, `-30m`, `+1h`, an ISO-8601 instant, a local date-time, `HH:mm`, or epoch milliseconds) | None |
| `--end` | Window end, a time point | now |

There is no `--limit`: the list is a discovery list and shows every row.

A header line gives the window, `--host` when set, and the row count. Then one row per service, sorted by name, printed as stored (`unknown_service` included, because it passes to `--service` of later commands):

- `HOSTS`: the hosts in natural order (`db2` before `db10`), at most 5, then `+N`. `-` when the service has no host label.
- `PROFILERS`: `asprof`, `ebpf`, then any other value as written, then `unknown` for profiles with no `profiler` label.
- `TYPES`: the short names present, in the order `cpu`, `alloc`, `lock`, `wall`. Each is valid for `--type`.

An empty window prints `No service sent profiles between <start> and <end>.`, then which sources can send: eBPF profiles every process on every node, async-profiler sends as `cassandra` only while `cassandra profile start` runs, Presto and Trino send through the Java agent, and a managed OpenSearch domain sends none.

### Exit codes

- 0: the read succeeded, including an empty window.
- Non-zero: Pyroscope was unreachable, timed out, answered with an error, or sent a response the CLI could not read; the message names Pyroscope. A redirect cluster is refused with a message, and no request is made.

### JSON schema `profiling.services.v1`

```json
{
  "schema": "profiling.services.v1",
  "window": { "start": "2026-12-19T17:00:00Z", "end": "2026-12-19T18:00:00Z" },
  "services": [
    {
      "service": "cassandra",
      "hosts": ["db0", "db1"],
      "profilers": ["asprof", "ebpf"],
      "types": ["cpu", "alloc"],
      "nativeTypes": [
        "memory:alloc_in_new_tlab_bytes:bytes:space:bytes",
        "process_cpu:cpu:nanoseconds:cpu:nanoseconds"
      ]
    }
  ]
}
```

`hosts` lists every host, not five. `service` is `null` for profiles with no service name, and `profilers` ends with `unknown` for profiles with no `profiler` label, as in the text. `types` holds the short names; `nativeTypes` holds every Pyroscope profile type ID, mapped to a short name or not. Times are ISO-8601 UTC. A changed field is a new schema version.
