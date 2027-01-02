# kit phase services QA (issue 1440)

Checks the split of `KitRunnerCommand` into kit phase services, and the shared workload lifecycle in `cassandra start`, `restart` and `stop`. Every command runs through `$EDB`, a wrapper that cds into the workspace. After each step, record `jq .runningKits state.json`.

## Cluster
`$EDB init kitphase-qa --db.count 2 --app.count 0 --db.instance-type c6id.xlarge --tag embark_offhours=off --up`

## Kit: memcached
1. `$EDB kit install memcached --memory 1024`. Pass: exit 0, kit directory exists, no running workload recorded.
2. `$EDB memcached start`. Pass: exit 0; memcached is a running workload; endpoints print; the memcached dashboard is in Grafana; the memcached metrics scrape target is registered (memcached series in Mimir within 2 minutes).
3. `$EDB memcached start` again. Pass: non-zero exit with a collision message; state unchanged.
4. `$EDB memcached stop`. Pass: exit 0; memcached is no longer a running workload; no memcached pods remain.
5. `$EDB memcached start`, then `$EDB memcached uninstall` while it runs. Pass: the stop phase runs first; the workload is removed from state; the kit directory is gone; no memcached pods or PVCs remain.

## Cassandra
6. `$EDB cassandra use 5.0 --hosts db0` (db1 gets no version).
7. `$EDB cassandra restart`. Pass: exit 1 before any node restarts; the message names db1 and `cassandra use`, ends with "before restarting", prints once, and has no exception class name.
8. `$EDB cassandra start`. Pass: exit 1; the message names db1, ends with "before starting", prints once, and has no exception class name.
9. `$EDB cassandra use 5.0`, then `$EDB cassandra start`. Pass: both nodes up (`nodetool status` UN x2); cassandra is a running workload; "Starting Cassandra on dbN..." prints once per node.
10. `$EDB cassandra restart`, then `$EDB cassandra restart --hosts db0`. Pass: exit 0; nodes come back UN; cassandra stays a running workload; the first prints "Restarting cassandra service on db0, db1." and the second "Restarting cassandra service on db0."
11. `$EDB cassandra stop`. Pass: exit 0; cassandra is no longer a running workload.

## End
`$EDB down --auto-approve`.
