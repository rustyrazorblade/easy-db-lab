# Lab Plan: tracing search QA (#1354)

Fixtures F1 to F4 from `openspec/changes/tracing-search/design.md`.  Run with `$EDB` set to the workspace wrapper.

## F1. Cluster

`$EDB init <name> --db.count 3 --app.count 2 --opensearch.enable --tag embark_offhours=off --up`

## F2. Workloads

- Two cassandra-easy-stress KeyValue jobs for 15 min.  Record `kubectl get pods -o wide` through the workspace wrapper; the drivers must be on app0 and app1, else stop one job and start it again.
- The neo4j kit, driven over HTTP Cypher.
- sysbench.

## F3. Errors

While stress runs at CL ALL, stop Cassandra on one db node for 2 minutes, then start it.

## F4. Synthetic trace

Run the script in `test-plans/tracing-synthetic-trace.md`.

## Checks

1. `tracing search -s cassandra-easy-stress`, `--operation`, `--min-duration`/`--max-duration`, `--attr` (int and string), `--json | jq`; the footer says "newest" and prints a `tracing get <id> --start .. --end ..` line whose window covers the trace.  Open an ID through Tempo's trace-by-ID API.
2. `--host app1` rows all show app1; `--host db1` on stress prints the no-traces line.  Same on `qa-synthetic`.
3. After F3, every `--errors` row has `!`, and an error span exists in each.
4. `--query '{ resource.service.name = "qa-synthetic" }'` returns the synthetic trace; `--query` with `-s` is refused naming `--service`.
5. `tracing search -s sysbench` and `-s opensearch` print the no-traces line and exit 0; `opensearch status` shows the domain up.
6. `logs query --start -30m --end -10m` returns only lines in range.  Scale Loki to 0: `logs query` exits non-zero and names Loki and the window.  Scale to 1: `logs query --since 2m` returns new lines.
7. Bad windows: `logs query --since 1h --start -2h` and `tracing search --start -1h --end -2h` print one clear message and exit non-zero.  `tracing search --since 10s` and `--start now --end +10m` exit 0.
8. Cost rows: wall time and response bytes per command; `inspectedBytes`/`inspectedTraces` for the default search, `--errors` with no errors, and `--since 6h`; Tempo and Mimir memory and CPU before and during; `tempo_discarded_spans_total` and collector failed-send counters unchanged; extrapolation of bytes scanned to 100 nodes.
