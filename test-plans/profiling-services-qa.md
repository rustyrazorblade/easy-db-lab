# profiling services QA (issue 1379, PR 1422)

Fixtures P1 to P3 from openspec/changes/profiling-services/design.md. Every command runs through `$EDB`, a wrapper that cds into the workspace.

## P1 cluster
`$EDB init profsvc-qa --db.count 3 --app.count 2 --db.instance-type c6id.2xlarge --app.instance-type c6id.2xlarge --opensearch.enable --tag embark_offhours=off --up`

## P3 (before any workload)
`$EDB profiling services` ; row count recorded. Pass: only `ebpf` services.

## P2 workloads
- `cassandra use 5.0`, `cassandra start`, `cassandra stress start -- KeyValue -d 15m`.
- `cassandra profile start -- -e cpu --alloc 512k --lock 10ms` (all db), then `-- -e wall`, then `--hosts db0 -- -e cpu`, then `--hosts db1 --loop 5m -- -e cpu`, then `--hosts db2 --loop 10s -- -e cpu`. Each phase shortened to 5 minutes.
- Kits neo4j, sysbench, clickhouse, trino, presto, each with its own load step.

## Checks
1. P3 lists only ebpf services.
2. After P2, `profiling services` and `--json`: cassandra db0..db2, `asprof,ebpf`, `cpu,alloc,lock,wall`; presto and trino on app nodes with `asprof,ebpf`; neo4j, sysbench, clickhouse as `<namespace>/<container>` with `ebpf`,`cpu`; nothing names OpenSearch; compare with Grafana Pyroscope service list. If wall is missing, record cassandra `nativeTypes`.
3. `--host db0` lists cassandra `asprof,ebpf`; `--host <app with presto worker>` lists presto `asprof`.
4. `--json | jq` holds every host and nativeTypes; `--since 2d` and `--since 7d` succeed; record wall time.
5. An empty window exits 0 with the hint.
6. Newest asprof point lag (SelectSeries curl on control node, profiler="asprof", group by hostname) <= 2 loops + 2 min at end of the default 15 s session and of the `--loop 10s` session.
7. Scale Pyroscope to 0 with the workspace kubectl wrapper: command exits non-zero naming Pyroscope; scale back: succeeds.

## Cost rows
Per call: wall time, response bytes, debug-log series read elapsed and bytes; Pyroscope `kubectl top pod` before and during.

## End
`$EDB down --auto-approve`.
