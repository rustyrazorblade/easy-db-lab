---
name: tracing
description: Search this cluster's traces from the command line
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

Raw TraceQL:
1. `easy-db-lab tracing search --query '{ resource.service.name = "cassandra-easy-stress" && status = error }'` — sent to Tempo unchanged; it reads every cluster in the tenant unless the query names `resource.cluster`. Do not combine `--query` with the filter options.
2. `easy-db-lab tracing search -s cassandra-easy-stress --json` — one JSON object (`tracing.search.v1`) for scripts.

Notes:
- The hosts column shows the hosts of up to 3 matched spans (`db0`, `db0+2`, `db0+2…` when more matched). With `--errors` it can show other services' hosts, because the error span may belong to another service.
- `--attr k=v` sends an integer, a decimal, `true` or `false` unquoted, and anything else as a string. A string attribute that holds `42` needs `--query`.
- The default `--sort recent` lists the newest matching traces. `--sort duration` lists the slowest.
- `tracing services` counts spans sent, and the stress job samples 1% of requests, so a count is a fraction of the requests made. A window must be at least 1m. A count can read too high when its producer had no sample in the minute before the window start (a collector restart, or a producer paused over a minute): the count then also holds spans sent before the window.
- Time points (`--start`, `--end`): `now`, `-30m`, `+1h`, an ISO-8601 instant, a local date-time, `HH:mm`, or epoch milliseconds.

Related: `observability`.
