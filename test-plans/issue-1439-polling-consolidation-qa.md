# Lab Plan: One kernel poll and one Prometheus text parser (#1439)

## Objective

Validate on a real cluster that every poll moved onto the kernel poll still works: the SSH wait, the control-plane gate, the pod sysctl probe, the rollout and pod readiness waits and the control-plane sampler in `up`; the kit stop wait (`awaitPodsGone` on `K8sReadOperations`); and the Tempo drain, the backend scale-down and the collector stop (`awaitPodsGone` on a client) in `down`.

Success: `up` exits 0, Cassandra shows `UN`, the memcached kit starts and stops (the stop returns once its pods are gone), and `down` drains Tempo, scales the backends down, stops the collectors and exits 0 with no poll failure, timeout or `CancellationException` in the output.

## Cluster Name

edbl-1439-qa

## Datacenters

single

## Environment

1 db node and the control node (default instance types). Database: Cassandra (default version). Uses the branch build (`installDist`) as `$EDB`.

## Steps

### 1. Provision

```bash
$EDB init edbl-1439-qa --db 1 --app 0 --up --tag embark_offhours=off
```

Expect: `up` exits 0. The output shows the node online and the control plane Ready, with no poll failure.

### 2. Cassandra start

```bash
$EDB cassandra use 5.0
$EDB cassandra start
$EDB cassandra nt status
```

Expect: one `UN` line.

### 3. Kit start and stop

```bash
$EDB kit install memcached
$EDB memcached start
$EDB memcached status
$EDB memcached stop
"$(dirname "$EDB")/bin/kubectl" get pods -A -l easydblab/kit=memcached
```

Expect: `start` waits for the deployment. `stop` returns once the pods are gone, and `kubectl` lists no memcached pod.

### 4. Tear down

```bash
$EDB down --auto-approve
```

Expect: `down` flushes Tempo, scales the backends down and stops the collectors, then exits 0.
