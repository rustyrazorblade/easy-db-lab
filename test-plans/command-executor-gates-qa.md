# Lab Plan: Command executor gates and hooks (#1438)

## Objective

Validate on a real cluster that the command executor, now split into ordered gates and post-success hooks, runs every command the same way as before. The run covers a first-run `init` and `up` in a fresh workspace, the incremental backup hook after a `@TriggerBackup` command, the merged tunnel outcome that `status` reads, and `down`.

Success: every step below exits 0 with the output it expects, and `down` leaves no AWS resources.

## Cluster Name

edbl-1438-qa

## Datacenters

single

## Environment

1 db node, no app node, default instance types: the smallest shape. Database: Cassandra (default version). Uses the worktree build (`installDist`) as `$EDB`.

## Steps

### 1. First-run provision

```bash
$EDB init edbl-1438-qa --db 1 --up --tag embark_offhours=off
```

Expect:
- `init` binds the fresh workspace to the default profile (the workspace-bound line), and writes `state.local.json`.
- `up` finishes with exit 0.
- `up` carries `@TriggerBackup`, so the incremental backup line follows it (`Incremental backup` complete, with a file count).

### 2. Status reads the tunnel

```bash
$EDB status; echo "exit=$?"
```

Expect: exit 0. Every section that reads the cluster through the tunnel (nodes, Kubernetes pods) is filled in. No "degraded" error.

### 3. A `@TriggerBackup` command runs the backup hook

```bash
$EDB cassandra use 5.0; echo "exit=$?"
```

Expect: exit 0, followed by the incremental backup line for the changed configuration files.

### 4. Status after the tunnel is stopped

```bash
$EDB socks stop
$EDB status; echo "exit=$?"
```

Expect: `status` starts a new tunnel and exits 0 with the same filled-in sections as step 2.

### 5. Teardown

```bash
$EDB down --auto-approve; echo "exit=$?"
```

Expect: exit 0, and no instances, VPC or security groups left for `edbl-1438-qa`.
