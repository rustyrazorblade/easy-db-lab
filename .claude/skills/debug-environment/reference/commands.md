# Easy-DB-Lab Command Reference

This is a quick reference for easy-db-lab commands useful during debugging.

## Running Commands

```bash
# Run a command
easy-db-lab <command> [options]

# From a source checkout, use the wrapper in the repo instead
bin/easy-db-lab <command> [options]
```

## Cluster Management Commands

### `status`
Display the full environment status: the cluster overview, the nodes with their live instance state, networking, the security group rules, the S3 bucket, and the Spark and OpenSearch resources when configured.

```bash
easy-db-lab status
```

**Use when:** You need cluster details, or want to verify that nodes are running and the environment is configured as expected.

---

### SSH to a node (plain `ssh`)
SSH into a specific cluster node. This is plain `ssh` with the workspace's `sshConfig`, not an `easy-db-lab` subcommand; after sourcing `env.sh` the `-F sshConfig` is not needed.

```bash
# SSH to control node
ssh -F sshConfig control0

# SSH to first database node
ssh -F sshConfig db0

# SSH to the third database node
ssh -F sshConfig db2
```

**Use when:** Need direct shell access to investigate issues.

---

## Database Commands

### `cassandra list`
List the Cassandra versions you can install, and the ones on each node.

```bash
easy-db-lab cassandra list
```

**Use when:** You need to see which Cassandra versions are available or installed.

---

### `cassandra start`
Start Cassandra on all nodes.

```bash
easy-db-lab cassandra start
```

**Use when:** The database is stopped on the nodes and needs to be started.

---

### `cassandra stop`
Stop the database on the selected nodes (all nodes by default).

```bash
easy-db-lab cassandra stop
```

**Use when:** You need to stop the database cleanly.

---

### `cassandra restart`
Restart Cassandra.

```bash
easy-db-lab cassandra restart
```

**Use when:** A configuration change needs a database restart, or the database is in a bad state.

---

## Observability Commands

### `logs query`
Query logs from Loki. Without `--query` the query is scoped to this cluster.

```bash
# Recent logs from every source (default: last hour, 100 lines)
easy-db-lab logs query

# One source on one host
easy-db-lab logs query --source cassandra --host db0

# A systemd unit, with a text filter and a time range
easy-db-lab logs query --source journald --unit cassandra.service --grep ERROR --since 30m

# Raw LogQL, sent unchanged (not scoped to this cluster)
easy-db-lab logs query --query '{cluster="<cluster>", service_name="cassandra"} |= "Exception"'
```

**Use when:** Investigating issues through log analysis.

---

### `grafana backup`
Back up Grafana annotations to S3. Metrics and logs need no backup: Mimir and Loki write to S3 as they run, and `down` flushes both before teardown.

```bash
easy-db-lab grafana backup
```

**Use when:** Preserving annotations before cluster destruction.

---

### `grafana update-config`
Update Grafana configuration and dashboards.

```bash
easy-db-lab grafana update-config
```

**Use when:**
- Dashboards need to be updated
- Grafana configuration changed
- New dashboards added

---

## Kubernetes Commands

There is no `easy-db-lab k8s` or `easy-db-lab service` command. Use kubectl from the workspace: `source env.sh` puts `<workspace>/bin` first on `PATH` and sets `KUBECONFIG`, so the `kubectl` wrapper reaches the cluster through its tunnel.

```bash
source env.sh

# List resources
kubectl get pods -A
kubectl get deployments,services -n monitoring

# Logs from a pod (previous container, or follow)
kubectl logs <pod-name> -n <namespace>
kubectl logs <pod-name> -n <namespace> --previous
kubectl logs <pod-name> -n <namespace> --follow

# Details and events for a resource
kubectl describe pod <pod-name> -n <namespace>
kubectl describe deployment <name> -n <namespace>

# Run a command in a pod
kubectl exec <pod-name> -- ls -la
kubectl exec -it <pod-name> -c <container-name> -- /bin/bash
```

**Use when:** Investigating pod failures or service issues.

---

## Service Commands

Start, stop and restart the database with `cassandra start|stop|restart` (see Database Commands). Any other node service is a systemd unit: use the direct systemd commands below.

---

## Direct Command Execution

For debugging, you can also use these direct approaches:

### Direct SSH (using sshConfig)
```bash
# SSH to any node
ssh -F sshConfig <node-name>

# Execute command on remote node
ssh -F sshConfig <node-name> "command"

# Copy files
scp -F sshConfig <node-name>:/path/to/file ./local/path
```

### Direct Kubectl (using the workspace kubectl wrapper)
```bash
# Source the workspace env (kubectl wrapper first on PATH, KUBECONFIG set)
source env.sh

# Then use kubectl normally
kubectl get pods -A
kubectl logs <pod-name>
kubectl describe pod <pod-name>
kubectl exec -it <pod-name> -- /bin/bash
```

### Direct Systemd Commands (via SSH)
```bash
# Check service status
ssh -F sshConfig db0 "systemctl status cassandra"

# View service logs
ssh -F sshConfig db0 "journalctl -u cassandra -n 100"

# Check failed services
ssh -F sshConfig db0 "systemctl list-units --failed"
```

### Direct Docker Commands (via SSH)
```bash
# List containers
ssh -F sshConfig control0 "docker ps"

# View container logs
ssh -F sshConfig control0 "docker logs <container-name>"

# Execute in container
ssh -F sshConfig control0 "docker exec -it <container> /bin/bash"
```

---

## Common Debugging Workflows

### Workflow 1: Service Not Starting

```bash
# 1. Check overall status
easy-db-lab status

# 2. SSH to the node
ssh -F sshConfig db0

# 3. Check systemd service
systemctl status <service>
journalctl -u <service> -n 100

# 4. Check resource usage
df -h
free -h
top
```

### Workflow 2: Pod Not Running

```bash
# 1. List pods
source env.sh
kubectl get pods -A

# 2. Describe the pod
kubectl describe pod <pod-name> -n <namespace>

# 3. Check logs
kubectl logs <pod-name> -n <namespace>

# 4. Check events
kubectl get events -n <namespace> --sort-by='.lastTimestamp'
```

### Workflow 3: Observability Stack Issue

```bash
# 1. Check if Grafana is accessible
curl http://<control-ip>:3000

# 2. Check observability pods
source env.sh
kubectl get pods -n monitoring
kubectl get pods -n grafana

# 3. Check specific service logs
kubectl logs -l app.kubernetes.io/name=mimir
kubectl logs -l app.kubernetes.io/name=loki

# 4. Update Grafana config if needed
easy-db-lab grafana update-config
```

### Workflow 4: Connectivity Issues

```bash
# 1. Verify environment files
ls -la sshConfig kubeconfig state.json

# 2. Test SSH
ssh -F sshConfig control0 "echo 'SSH OK'"

# 3. Test K8s
source env.sh
kubectl cluster-info

# 4. Check network connectivity
ssh -F sshConfig control0 "ping -c 3 8.8.8.8"
ssh -F sshConfig control0 "curl -I http://google.com"
```

### Workflow 5: Recent Code Changes Breaking Deployment

```bash
# 1. Check what changed
git diff main

# 2. Focus on config changes
git diff main -- src/main/resources/
git diff main -- src/main/kotlin/com/rustyrazorblade/easydblab/configuration/

# 3. Rebuild
./gradlew installDist

# 4. Check for build issues (detekt needs JDK 21)
./gradlew detekt
./gradlew ktlintCheck

# 5. Review specific manifest changes
git diff main -- src/main/kotlin/com/rustyrazorblade/easydblab/configuration/*/
```

---

## Tips

1. **Always check environment files first:** Ensure `sshConfig`, `kubeconfig`, and `state.json` exist
2. **Use verbose output:** Add `-v` or `--verbose` to commands when available
3. **Check logs systematically:** Start with high-level status, drill down to specific services
4. **Source env.sh:** Always `source env.sh` in the workspace before kubectl commands: it puts `<workspace>/bin` first on `PATH`, so `kubectl` is the proxy-aware wrapper, and sets `KUBECONFIG`
5. **Use SSH config:** Always use `-F sshConfig` with SSH commands for correct configuration
6. **Check recent changes:** If on a feature branch, `git diff main` is your friend
7. **Resource usage matters:** Always check disk, memory, and CPU when services fail
8. **Events tell stories:** K8s events and systemd journal often have the answers
