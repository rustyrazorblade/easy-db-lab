# Easy-DB-Lab Command Reference

This is a quick reference for easy-db-lab commands useful during debugging.

## Running Commands

All commands are executed via the JAR file:

```bash
# Build first if needed
./gradlew shadowJar

# Run a command
java -jar build/libs/easy-db-lab-*-all.jar <command> [options]

# Or use the alias if configured
easy-db-lab <command> [options]
```

## Cluster Management Commands

### `status`
Display the full environment status: the cluster overview, the nodes with their live instance state, networking, the security group rules, the S3 bucket, and the Spark and OpenSearch resources when configured.

```bash
easy-db-lab status
```

**Use when:** You need cluster details, or want to verify that nodes are running and the environment is configured as expected.

---

### `ssh <node>`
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

### `k8s list`
List Kubernetes resources.

```bash
# List all resources
easy-db-lab k8s list

# List specific resource type
easy-db-lab k8s list pods
easy-db-lab k8s list deployments
easy-db-lab k8s list services

# List in specific namespace
easy-db-lab k8s list pods -n monitoring
```

**Use when:** Need to see K8s resources without manually using kubectl.

---

### `k8s logs <pod>`
Get logs from a Kubernetes pod.

```bash
# Get logs from pod
easy-db-lab k8s logs <pod-name>

# Get logs from pod in specific namespace
easy-db-lab k8s logs <pod-name> -n <namespace>

# Get previous logs (from crashed container)
easy-db-lab k8s logs <pod-name> --previous

# Follow logs
easy-db-lab k8s logs <pod-name> --follow
```

**Use when:** Investigating pod failures or service issues.

---

### `k8s describe <resource>`
Describe a Kubernetes resource.

```bash
# Describe a pod
easy-db-lab k8s describe pod <pod-name>

# Describe in specific namespace
easy-db-lab k8s describe pod <pod-name> -n <namespace>

# Describe other resources
easy-db-lab k8s describe deployment <name>
easy-db-lab k8s describe service <name>
```

**Use when:** Need detailed information about a resource, including events.

---

### `k8s exec <pod> -- <command>`
Execute a command in a pod.

```bash
# Run command in pod
easy-db-lab k8s exec <pod-name> -- ls -la

# Interactive shell
easy-db-lab k8s exec <pod-name> -it -- /bin/bash

# Execute in specific container (multi-container pods)
easy-db-lab k8s exec <pod-name> -c <container-name> -- <command>
```

**Use when:** Need to run commands inside a container for debugging.

---

## Service Commands

### `service start <service>`
Start a specific service.

```bash
easy-db-lab service start cassandra
```

**Use when:** Need to start a stopped service.

---

### `service stop <service>`
Stop a specific service.

```bash
easy-db-lab service stop cassandra
```

**Use when:** Need to stop a running service.

---

### `service restart <service>`
Restart a specific service.

```bash
easy-db-lab service restart cassandra
```

**Use when:** Service configuration changed or service is in bad state.

---

### `service status <service>`
Check service status.

```bash
easy-db-lab service status cassandra
```

**Use when:** Verifying if a specific service is running.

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

### Direct Kubectl (using kubeconfig)
```bash
# Export kubeconfig
export KUBECONFIG=$(pwd)/kubeconfig

# Then use kubectl normally
kubectl get pods -A
kubectl logs <pod-name>
kubectl describe pod <pod-name>
kubectl exec -it <pod-name> -- /bin/bash
```

### Direct Systemd Commands (via SSH)
```bash
# Check service status
ssh -F sshConfig db-0 "systemctl status cassandra"

# View service logs
ssh -F sshConfig db-0 "journalctl -u cassandra -n 100"

# Check failed services
ssh -F sshConfig db-0 "systemctl list-units --failed"
```

### Direct Docker Commands (via SSH)
```bash
# List containers
ssh -F sshConfig control "docker ps"

# View container logs
ssh -F sshConfig control "docker logs <container-name>"

# Execute in container
ssh -F sshConfig control "docker exec -it <container> /bin/bash"
```

---

## Common Debugging Workflows

### Workflow 1: Service Not Starting

```bash
# 1. Check overall status
easy-db-lab status

# 2. SSH to the node
easy-db-lab ssh db-0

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
export KUBECONFIG=$(pwd)/kubeconfig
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
export KUBECONFIG=$(pwd)/kubeconfig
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
ssh -F sshConfig control "echo 'SSH OK'"

# 3. Test K8s
export KUBECONFIG=$(pwd)/kubeconfig
kubectl cluster-info

# 4. Check network connectivity
ssh -F sshConfig control "ping -c 3 8.8.8.8"
ssh -F sshConfig control "curl -I http://google.com"
```

### Workflow 5: Recent Code Changes Breaking Deployment

```bash
# 1. Check what changed
git diff main

# 2. Focus on config changes
git diff main -- src/main/resources/
git diff main -- src/main/kotlin/com/rustyrazorblade/easydblab/configuration/

# 3. Rebuild
./gradlew clean shadowJar

# 4. Check for build issues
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
4. **Export KUBECONFIG:** Always `export KUBECONFIG=$(pwd)/kubeconfig` before kubectl commands
5. **Use SSH config:** Always use `-F sshConfig` with SSH commands for correct configuration
6. **Check recent changes:** If on a feature branch, `git diff main` is your friend
7. **Resource usage matters:** Always check disk, memory, and CPU when services fail
8. **Events tell stories:** K8s events and systemd journal often have the answers
