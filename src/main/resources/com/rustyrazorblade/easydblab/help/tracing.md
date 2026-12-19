---
name: tracing
description: Search this cluster's traces from the command line
---
# Tracing

Search the traces Tempo holds for this cluster. Run from the workspace dir, after `up`. A trace is searchable about 30 seconds after it arrives. The window is the last hour unless you give `--since`, or `--start` and `--end`.

Find failing requests:
1. `easy-db-lab tracing search -s cassandra-easy-stress --errors` — traces with an error span anywhere in them; the `!` column marks them.
2. `easy-db-lab tracing search -s cassandra-easy-stress --errors --since 6h -n 50` — a longer window and more rows.
3. Copy the `easy-db-lab tracing get ...` command the footer prints for the first row.

Find one host's traces:
1. `easy-db-lab tracing search -s cassandra-easy-stress --host app1` — only traces with a span from that host.
2. `easy-db-lab tracing search -s cassandra-easy-stress --min-duration 500ms --max-duration 2s` — filter on the trace's duration.
3. `easy-db-lab tracing search -s cassandra-easy-stress --attr http.status_code=500` — filter on a span attribute; repeat `--attr` for more.

Raw TraceQL:
1. `easy-db-lab tracing search --query '{ resource.service.name = "cassandra-easy-stress" && status = error }'` — sent to Tempo unchanged; it reads every cluster in the tenant unless the query names `resource.cluster`. Do not combine `--query` with the filter options.
2. `easy-db-lab tracing search -s cassandra-easy-stress --json` — one JSON object (`tracing.search.v1`) for scripts.

Notes:
- The hosts column shows the hosts of up to 3 matched spans (`db0`, `db0+2`, `db0+2…` when more matched). With `--errors` it can show other services' hosts, because the error span may belong to another service.
- `--attr k=v` sends an integer, a decimal, `true` or `false` unquoted, and anything else as a string. A string attribute that holds `42` needs `--query`.
- The default `--sort recent` lists the newest matching traces.
- Time points (`--start`, `--end`): `now`, `-30m`, `+1h`, an ISO-8601 instant, a local date-time, `HH:mm`, or epoch milliseconds.

Related: `observability`.
