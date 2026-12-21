---
name: tracing
description: Search this cluster's traces and read one trace from the command line
---
# Tracing

Search the traces Tempo holds for this cluster. Run from the workspace dir, after `up`. A trace is searchable about 30 seconds after it arrives. The window is the last hour unless you give `--since`, or `--start` and `--end`.

Find failing requests:
1. `easy-db-lab tracing search -s cassandra-easy-stress --errors` — traces with an error span anywhere in them; the `!` column marks them.
2. `easy-db-lab tracing search -s cassandra-easy-stress --errors --since 6h -n 50` — a longer window and more rows.
3. Copy the `tracing get` command the footer prints for the first row.

Find one host's traces:
1. `easy-db-lab tracing search -s cassandra-easy-stress --host app1` — only traces with a span from that host.
2. `easy-db-lab tracing search -s cassandra-easy-stress --min-duration 500ms --max-duration 2s` — filter on the trace's duration.
3. `easy-db-lab tracing search -s cassandra-easy-stress --attr http.status_code=500` — filter on a span attribute; repeat `--attr` for more.

Which services send spans:
1. `easy-db-lab tracing services` — each service with spans in the window, its span count and its ten busiest operations.
2. `easy-db-lab tracing services --since 6h --json` — every operation, as one JSON object (`tracing.services.v1`).

Find the slowest requests:
1. `easy-db-lab tracing search -s cassandra-easy-stress --sort duration` — the slowest traces in the window; the footer says how many it searched and at what floor.
2. `easy-db-lab tracing search -s cassandra-easy-stress --operation read --sort duration -n 50` — one operation, more rows (at most 500).

Compare the latency of operations:
1. `easy-db-lab tracing aggregate --service cassandra-easy-stress` — one row per operation: count, rate, error percent, p50, p95, p99, the top bucket reached and an exemplar trace ID.
2. `easy-db-lab tracing aggregate --service cassandra-easy-stress --by host` — the same, grouped by host, to see whether one host is slow.
3. `easy-db-lab tracing aggregate --service cassandra-easy-stress --sort errors --since 6h` — worst error percent first, over a longer window.
4. Copy the `tracing get` command the footer prints for the exemplar of the first row that has one, to see why that request was slow.
5. `easy-db-lab tracing aggregate --service cassandra-easy-stress --json` — one JSON object (`tracing.aggregate.v1`) for scripts, with at most `--limit` groups.

See why one trace was slow:
1. `easy-db-lab tracing get 0af7651916cd43dd8448eb211c80319c --start 2026-12-19T16:59:05Z --end 2026-12-19T17:09:06Z` — the trace as a span tree; siblings with the same service and operation fold into one `×N` line. Use the ID and window the search footer prints.
2. `easy-db-lab tracing get 0af7651916cd43dd8448eb211c80319c --critical-path` — only the spans that set the trace's end; a slow call and the retry after it both show.
3. `easy-db-lab tracing get 0af7651916cd43dd8448eb211c80319c --min-duration 5ms --depth 4` — hide short spans and deep levels; the footer counts what was hidden.
4. `easy-db-lab tracing get 0af7651916cd43dd8448eb211c80319c --attributes --no-collapse --max-lines 0` — every span with its attributes, no fold, no line cap.
5. `easy-db-lab tracing get 0af7651916cd43dd8448eb211c80319c --json` — one JSON object (`tracing.get.v1`) for scripts.

Raw TraceQL:
1. `easy-db-lab tracing search --query '{ resource.service.name = "cassandra-easy-stress" && status = error }'` — sent to Tempo unchanged; it reads every cluster in the tenant unless the query names `resource.cluster`. Do not combine `--query` with the filter options.
2. `easy-db-lab tracing search -s cassandra-easy-stress --json` — one JSON object (`tracing.search.v1`) for scripts.

Notes:
- The hosts column shows the hosts of up to 3 matched spans (`db0`, `db0+2`, `db0+2…` when more matched). With `--errors` it can show other services' hosts, because the error span may belong to another service.
- `--attr k=v` sends an integer, a decimal, `true` or `false` unquoted, and anything else as a string. A string attribute that holds `42` needs `--query`.
- The default `--sort recent` lists the newest matching traces. `--sort duration` lists the slowest.
- `tracing services` counts spans sent, not requests: a producer may sample its traces (the stress job sends 1% of requests), so a count can be a fraction of the requests made. A window must be at least 1m. A count can read too high when its producer had no sample in the minute before the window start (a collector restart, or a producer paused over a minute): the count then also holds spans sent before the window.
- Time points (`--start`, `--end`): `now`, `-30m`, `+1h`, an ISO-8601 instant, a local date-time, `HH:mm`, or epoch milliseconds.
- `tracing get` takes 1 to 32 hex digits, in either case, and looks the trace up in the window (the last hour unless you pass `--since`, or `--start` and `--end`). A trace Tempo holds with no span in the window says it exists but has no span there; a trace Tempo does not hold is "not found". Widen the window for either. A window that starts now or later is refused: set `--start` earlier. The lookup is by ID across all clusters in the tenant; a trace of another cluster is marked `(from cluster ...)`.
- `tracing aggregate` groups by `operation` (default), `status`, `method`, `route`, `http-status`, `db-system` or `host`, and sorts by `p99` (default), `rate` or `errors`. Percentiles come from histogram buckets from 2ms to 10s, so they are bucket estimates; `>10s` means above the top bucket. An exemplar shows `-` when none is held for the group: an old window, or one before a Mimir restart.
- The tree prints at most 200 lines; a footer says how many exist and `--max-lines 0` prints all.

Related: `observability`.
