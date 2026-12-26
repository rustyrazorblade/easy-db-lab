# Temporal

The `temporal` kit runs a [Temporal](https://temporal.io) service on the app nodes. It installs the official `temporalio/temporal` Helm chart, version 1.10.0 (Temporal Server 1.33.0), and stores its data in a database you already run on the cluster.

The kit deploys no database of its own. You name the persistence store with `--target` and, when needed, the visibility store with `--visibility`.

## Store matrix

Temporal needs two stores. The persistence store holds workflow state. The visibility store holds the data that workflow list and search queries read.

| `--target` | `--visibility` | Persistence | Visibility |
|---|---|---|---|
| `postgres` | (none) | PostgreSQL | the same PostgreSQL |
| `postgres` | `opensearch` | PostgreSQL | the AWS OpenSearch domain |
| `cassandra` | `postgres` | the built-in Cassandra | PostgreSQL |
| `cassandra` | `opensearch` | the built-in Cassandra | the AWS OpenSearch domain |
| `ferrosa` | `postgres` | FerrosaDB (CQL) | PostgreSQL |

- `--target` accepts any kit with a `postgresql` or `cql` endpoint, or `cassandra`, the Cassandra on the db nodes.
- `--visibility` accepts any kit with a `postgresql` or `opensearch` endpoint, or `opensearch`, the cluster's AWS OpenSearch domain (create the cluster with `--opensearch`).
- A CQL target needs `--visibility`. Temporal removed Cassandra visibility in Server 1.24, so `start` fails before helm runs when it is missing.
- If the visibility kit serves both OpenSearch and PostgreSQL, the kit uses OpenSearch.
- `--persistence` chooses only the persistence protocol. When you give `--visibility`, that store is the visibility store, whatever `--persistence` chooses. Without `--visibility`, the visibility store is the target's own PostgreSQL when persistence is SQL. If persistence is CQL, `start` fails, even when the target also serves PostgreSQL: add `--visibility`, or use `--persistence sql`.
- A PostgreSQL store needs a kit with the `sql` capability, which gives the user name. FerrosaDB serves the PostgreSQL protocol without it, so `--visibility ferrosa` fails at `start`.

## Quick start

```bash
easy-db-lab kit install postgres
easy-db-lab postgres start

easy-db-lab kit install temporal --target postgres
easy-db-lab temporal-postgres start
```

The instance is named `temporal-<target>`. With the built-in Cassandra and the OpenSearch domain:

```bash
easy-db-lab cassandra start
easy-db-lab kit install temporal --target cassandra --visibility opensearch
easy-db-lab temporal-cassandra start
```

Start Cassandra on every db node before you start Temporal. The replication factor counts every db node, so a Cassandra that runs on only some of them makes quorum writes fail.

## Flags

| Flag | Default | Description |
|---|---|---|
| `--target` | (required) | The persistence store: a kit with a `postgresql` or `cql` endpoint, or `cassandra` |
| `--visibility` | (none) | The visibility store: a kit with a `postgresql` or `opensearch` endpoint, or `opensearch` |
| `--history-shards` | `512` | The number of history shards. It cannot change after the first start against a store |
| `--persistence` | `auto` | `auto`, `cql` or `sql`: the protocol to use for a target that serves both. `auto` prefers CQL |

Two settings are fixed at the first `start` against a store. The history shard count is one. For a CQL store, the keyspace replication factor is the other: it is the smaller of 3 and the number of target hosts at that start. A later `start` does not change it, even if the target then has more or fewer hosts.

## Stores and names

The store names come from the instance name, with `-` as `_`. For `temporal-cassandra`:

- The keyspace or database is `temporal_cassandra`.
- The PostgreSQL visibility database and the OpenSearch index are `temporal_cassandra_visibility`.

The chart's schema Job creates the store and its schema on the first `start`, and finds them on the next one. The Job runs on an app node and retries while the store starts. It stops after 14 minutes (`activeDeadlineSeconds: 840`), below the 15-minute helm timeout, so a failed Job has stopped before helm does.

CQL store settings:

- The replication factor is the smaller of 3 and the number of target hosts at the first `start`. It does not change later.
- Reads and writes use `LOCAL_QUORUM`, and lightweight transactions use `LOCAL_SERIAL`.
- The built-in Cassandra lists every db node, and the driver discovers its peers.
- A kit CQL target (FerrosaDB) lists the first three of its hosts, with peer discovery off. Its CQL endpoint is a NodePort, which fronts no pod address that discovery would find.

An OpenSearch domain store uses HTTPS on port 443 and signs each request with the node's own AWS credentials.

## Endpoints

| Endpoint | Type | NodePort | Use |
|---|---|---|---|
| Frontend gRPC | `native` | 30733 | Temporal SDK clients and the `temporal` CLI |
| Web UI | `http` | 30808 | The Temporal Web UI, path `/` |

The kit declares the `temporal` capability, so a later kit can target it. The NodePorts are fixed, so one Temporal instance runs on a cluster at a time. `start` refuses a second instance before it writes anything, and names the instance that holds the ports. `kit install` takes an instance name of lower-case letters, digits and `-`. Temporal builds Service names from it, so it must be at most 51 characters. With a CQL store, the keyspace name (the instance name with `-` as `_`) must be at most 48 characters, the Cassandra limit. `start` also fails at once when the cluster has no app node.

## Check that it works

Run these in the admin tools pod. They create a namespace, which writes to the persistence store, and list workflows, which reads the visibility store:

```bash
kubectl exec deploy/temporal-postgres-admintools -- \
  temporal operator namespace create -n easydblab-smoke --address temporal-postgres-frontend:7233
kubectl exec deploy/temporal-postgres-admintools -- \
  temporal operator namespace describe -n easydblab-smoke --address temporal-postgres-frontend:7233
kubectl exec deploy/temporal-postgres-admintools -- \
  temporal workflow list -n easydblab-smoke --address temporal-postgres-frontend:7233
```

## Metrics

Each server pod (frontend, history, matching and worker) serves Prometheus metrics on port 9090 at `/metrics`. The cluster's collector scrapes them, and the metrics go to Mimir. The kit installs the Temporal dashboard in Grafana.

## Stop and uninstall

`stop` uninstalls the Helm release and deletes the two NodePort Services. It does not drop the database, keyspace or index, and it does not stop the target kit. The next `start` reuses the schema and the namespaces in it.

If you install the instance again with a different `--visibility`, Temporal starts with an empty visibility store. The old visibility data stays where it was and does not move.

## Version notes

- Temporal tests PostgreSQL 13 to 16. The postgres kit's default is 17.
- Temporal supports Cassandra 3.11, 4.0 and 5.0.4 or later for persistence, and OpenSearch 2 or later for visibility.
- FerrosaDB support depends on the lightweight transactions that Temporal's Cassandra store uses.
