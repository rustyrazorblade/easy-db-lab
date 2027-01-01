# kit phase services QA (issue 1440)

Checks the split of `KitRunnerCommand` into kit phase services, and the shared workload lifecycle in `cassandra start`, `restart` and `stop`. Every command runs through `$EDB`, a wrapper that cds into the workspace. After each step, record `jq .runningWorkloads state.json` (or the field that holds running workloads).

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
7. `$EDB cassandra restart`. Pass: non-zero exit before any node restarts; message names db1 and `cassandra use`, and ends with "before restarting".
8. `$EDB cassandra start`. Pass: non-zero exit; message names db1 and ends with "before starting".
9. `$EDB cassandra use 5.0`, then `$EDB cassandra start`. Pass: both nodes up (`nodetool status` UN x2); cassandra is a running workload.
10. `$EDB cassandra restart` and `$EDB cassandra restart --hosts db0`. Pass: exit 0; nodes come back UN; cassandra stays a running workload.
11. `$EDB cassandra stop`. Pass: exit 0; cassandra is no longer a running workload.

## End
`$EDB down --auto-approve`.
