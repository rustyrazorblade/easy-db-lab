# Lab Plan: Temporal kit on PostgreSQL, Cassandra and OpenSearch, with the reserved kit-ref targets (issues 1387, 1388, 1389, 1390, 1391)

## Objective

Prove on a real cluster the two changes the unit and integration tiers cannot reach:

- Change A (PR 1399): the reserved kit-ref targets `cassandra` and `opensearch`, the `TargetNotServed` remedy, the reserved kit names, and `cassandra restart` keeping Cassandra recorded as running.
- The `temporal` kit (PR 1405): it starts and answers requests on each persistence and visibility pairing.

The run also reads the real Temporal metric names from Mimir for the kit's `METRICS.md`, `metrics-catalog.json` and dashboard (tasks 4.2 and 4.3), and reads FerrosaDB's CQL datacenter for the ferrosa kit (task 6.2).

## Cluster Name

temporal-qa

## Datacenters

single

## Environment

- 3 db nodes, `i4i.2xlarge`: Cassandra and FerrosaDB share them, so each node needs room for both.
- 1 app node, `c6id.2xlarge`: the Temporal server, web and admintools pods.
- 1 control node (the `init` default).
- No OpenSearch domain at `init`. Step 4 checks the refusal before the domain exists, then starts the domain while the other checks run.
- Region `us-west-2`. Tag `embark_offhours=off`.
- This public file records no account number, bucket name or domain endpoint.

## Steps

### Conventions for every step

Each step after step 2 starts with `. "$(dirname "$EDB")/temporal-plan.env"`. It defines:

- `sshn <host> <command>`: SSH through the workspace `sshConfig`.
- `k <kubectl args>`: `sudo k3s kubectl` on `control0`. Never pass an argument with a space or a quote.
- `mq '<PromQL>'`: an instant Mimir query on `control0` in the `default` tenant.
- `tctl <instance> <temporal args>`: the `temporal` CLI in the instance's admintools pod, against its frontend.

A refusal step passes only when the command exits non-zero and its message names the reason and the remedy.

### 1. Provision the cluster

```bash
$EDB init temporal-qa --db.count 3 --db.instance-type i4i.2xlarge --app.count 1 --app.instance-type c6id.2xlarge --tag embark_offhours=off --up
```

**Pass:** exit 0.

### 2. Write the plan helpers

```bash
CLUSTER_DIR=$(dirname "$EDB")
cat > "$CLUSTER_DIR/temporal-plan.env" <<EOF
CLUSTER_DIR='$CLUSTER_DIR'
EOF
cat >> "$CLUSTER_DIR/temporal-plan.env" <<'EOF'
sshn() { ssh -F "$CLUSTER_DIR/sshConfig" "$@"; }
k() { sshn control0 "sudo k3s kubectl $*"; }
mq() { sshn control0 "curl -s -H 'X-Scope-OrgID: default' http://localhost:9009/prometheus/api/v1/query --data-urlencode query@-" <<<"$1"; }
tctl() { i="$1"; shift; sshn control0 "sudo k3s kubectl exec deploy/$i-admintools -- temporal $* --address $i-frontend:7233"; }
EOF
. "$CLUSTER_DIR/temporal-plan.env"
$EDB status
```

**Pass:** `status` lists 3 db nodes, 1 app node and the control node.

### 3. Cassandra lifecycle records the running kit (change A, the restart fix)

```bash
. "$(dirname "$EDB")/temporal-plan.env"
$EDB cassandra use 5.0
# Before start: the reserved target is refused, with a remedy.
$EDB kit install temporal --target cassandra --visibility postgres; echo "exit=$?"
$EDB cassandra start
$EDB cassandra nt status
$EDB kit list
$EDB cassandra stop
$EDB cassandra restart
$EDB cassandra nt status
$EDB kit list
```

**Pass:**
- The install before `cassandra start` fails with `TargetNotServed`, and the message tells you to run `cassandra start`.
- `nt status` shows 3 `UN` nodes after start and after restart.
- `kit list` (or `status`) shows Cassandra as running after start and after the stop-then-restart. Before the fix, restart lost it.

### 4. OpenSearch refusal, then start the domain

```bash
. "$(dirname "$EDB")/temporal-plan.env"
$EDB kit install postgres
$EDB postgres start
$EDB kit install temporal --target postgres --visibility opensearch; echo "exit=$?"
$EDB opensearch start
```

**Pass:** the temporal install fails, and the remedy names `opensearch start`. `opensearch start` returns (the domain keeps provisioning).

### 5. Reserved names

```bash
. "$(dirname "$EDB")/temporal-plan.env"
# --kit applies only with --from; the installed postgres kit dir is a valid source.
for n in cassandra opensearch Cassandra OpenSearch; do
  $EDB kit install --from "$(dirname "$EDB")/postgres" --kit "$n" --size 1Gi; echo "$n exit=$?"
done
$EDB kit install postgres --extension cassandra; echo "exit=$?"
$EDB cleanup --kit cassandra; echo "exit=$?"
```

**Pass:** the four `--kit` installs and the `--extension` install are refused with a reserved-name message. `cleanup --kit cassandra` runs (exit 0).

### 6. Temporal on PostgreSQL, with SQL visibility on the same PostgreSQL

```bash
. "$(dirname "$EDB")/temporal-plan.env"
$EDB kit install temporal --target postgres
$EDB temporal-postgres start
k get pods -l app.kubernetes.io/instance=temporal-postgres -o wide
k get jobs
tctl temporal-postgres operator cluster health
tctl temporal-postgres operator namespace create -n qa-smoke
tctl temporal-postgres operator namespace describe -n qa-smoke
tctl temporal-postgres workflow list -n qa-smoke
APP=$($EDB ip app0 --private)
sshn control0 "curl -s -o /dev/null -w '%{http_code}\n' http://$APP:30808/"
sshn control0 "nc -zv $APP 30733"
sleep 60
mq 'count by (__name__) ({__name__=~"service_requests|service_latency_bucket|persistence_requests"})'
mq 'count by (job) (up{kit="temporal-postgres"})'
$EDB kit uninstall temporal-postgres
```

**Pass:** the schema Job completes; the frontend, history, matching, worker, web and admintools pods are Ready; `cluster health` reports `SERVING`; the namespace create and describe round-trip; `workflow list` exits 0; the Web UI returns 200; the 30733 port is open; Mimir holds `service_requests`.

### 7. Temporal on Cassandra, with PostgreSQL visibility

```bash
. "$(dirname "$EDB")/temporal-plan.env"
$EDB kit install temporal --target cassandra --visibility postgres
$EDB temporal-cassandra start
```

Then run the same checks as step 6 for `temporal-cassandra`, and:

```bash
sshn db0 'cqlsh -e "DESCRIBE KEYSPACE temporal_cassandra" | head -3'
$EDB kit uninstall temporal-cassandra
```

**Pass:** the step 6 checks pass, and the keyspace exists with replication factor 3.

### 8. Temporal on Cassandra, with OpenSearch visibility (SigV4)

```bash
. "$(dirname "$EDB")/temporal-plan.env"
$EDB opensearch status
$EDB kit install temporal --target cassandra --visibility opensearch
$EDB temporal-cassandra start
```

Wait for `opensearch status` to show the domain active before the install. Then run the step 6 checks for `temporal-cassandra`, and uninstall it with `kit uninstall temporal-cassandra`.

**Pass:** the step 6 checks pass. The schema Job log shows the `temporal_cassandra_visibility` index created over HTTPS with signing.

### 9. FerrosaDB datacenter, then Temporal on FerrosaDB with PostgreSQL visibility

```bash
. "$(dirname "$EDB")/temporal-plan.env"
$EDB kit install ferrosa
$EDB ferrosa start
DB0=$($EDB ip db0 --private)
sshn db0 "cqlsh $DB0 30942 -e 'SELECT data_center, rack, release_version FROM system.local'"
$EDB kit install temporal --target ferrosa --visibility postgres
$EDB temporal-ferrosa start
```

Then run the step 6 checks for `temporal-ferrosa`, and uninstall both with `kit uninstall temporal-ferrosa` and `kit uninstall ferrosa`.

**Pass:** the `data_center` value is recorded for the ferrosa kit. The Temporal result is recorded either way: a FerrosaDB lightweight-transaction failure is a finding, not a plan failure.

### 10. Metric names for the kit docs and dashboard

Run this while a Temporal instance runs (before its uninstall in step 8).

```bash
. "$(dirname "$EDB")/temporal-plan.env"
mq 'count by (__name__) ({kit="temporal-cassandra"})'
```

**Pass:** the list of metric names is saved to the workspace as `temporal-metric-names.txt`.

### 11. Tear down

```bash
$EDB down --auto-approve
```

**Pass:** exit 0.
