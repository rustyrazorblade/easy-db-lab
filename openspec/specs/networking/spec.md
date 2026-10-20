# Networking

## Purpose

Manages access methods for reaching cluster nodes: SSH aliases, remote command execution, Tailscale VPN, a SOCKS5 proxy, and host discovery.
## Requirements
### Requirement: SSH Access with Aliases

The system MUST provide SSH access to all nodes with convenient shell aliases.

#### Scenario: Aliases available after sourcing environment

- **GIVEN** a running cluster
- **WHEN** the user sources the environment file
- **THEN** shell aliases are available for each node (e.g., c0, c1, s0).

#### Scenario: Invoking an alias opens a session

- **GIVEN** SSH aliases
- **WHEN** the user invokes an alias
- **THEN** an SSH session opens to the corresponding node using cluster-specific configuration.

### Requirement: SSH Key Distribution

The system MUST allow uploading additional authorized SSH keys to cluster nodes.

#### Scenario: Upload authorized keys

- **GIVEN** authorized key files in the local keys directory
- **WHEN** the user uploads keys
- **THEN** the keys are added to all cluster nodes for shared access.

### Requirement: Remote Command Execution

The system MUST allow executing arbitrary commands on cluster nodes via SSH.

#### Scenario: Run a command on targeted nodes

- **GIVEN** a running cluster
- **WHEN** the user executes a remote command with host filtering
- **THEN** the command runs on the targeted nodes and output is displayed.

#### Scenario: Per-node output is distinguished

- **GIVEN** multiple target nodes
- **WHEN** a command is executed
- **THEN** output from each node is distinguished (e.g., color-coded).

### Requirement: Tailscale VPN

The system MUST support Tailscale mesh VPN for secure access to cluster nodes.

#### Scenario: Start Tailscale

- **GIVEN** Tailscale credentials configured in the user profile
- **WHEN** the user starts Tailscale
- **THEN** the VPN daemon starts on cluster nodes with authentication and subnet route advertising.

#### Scenario: Check Tailscale status

- **GIVEN** a running Tailscale connection
- **WHEN** the user checks status
- **THEN** the VPN state is displayed.

#### Scenario: Stop Tailscale

- **GIVEN** a running Tailscale connection
- **WHEN** the user stops it
- **THEN** the VPN daemon is stopped on all nodes.

#### Scenario: `up` waits for the tailnet route before K3s

- **GIVEN** a cluster with Tailscale enabled
- **WHEN** `up` has started Tailscale on the control node
- **THEN** it probes the control node's private IP on port 22 from this machine, up to 24 times 5 seconds apart, and emits a progress event on each retry
- **AND** it proceeds to K3s as soon as one probe succeeds
- **AND** if every probe fails, it aborts with a message that names the subnet route to approve

### Requirement: SOCKS Proxy

The system MUST support a SOCKS5 proxy via SSH dynamic port forwarding as the access path to internal cluster services when Tailscale is not active. The proxy runs as a detached OS process that persists across JVM restarts, shared across invocations until `down` is called; its PID and port are recorded in `.socks5-proxy-state`.

The proxy MUST be started eagerly by the command executor rather than lazily by individual services: when cluster state exists, infrastructure is UP, and Tailscale is not active, the executor SHALL start (or reuse) the proxy before any command logic executes. Because starting the proxy is idempotent and the process persists, startup MUST be attempted unconditionally on every command invocation under those conditions, and no individual service SHALL be responsible for starting it.

When `tailscaleActive` is `true` in cluster state, the SOCKS proxy SHALL NOT be started or used; all traffic connects directly to cluster private IPs.

The `env.sh` environment file MUST NOT start the proxy itself. It SHALL read `SOCKS5_PROXY_PORT` from the proxy state file written by the CLI so that shell wrappers use the same port as the Kotlin CLI, rather than hardcoding a port.

#### Scenario: Proxy starts before command logic

- **GIVEN** a provisioned cluster with infrastructure UP and Tailscale not active
- **WHEN** any CLI command is invoked
- **THEN** the SOCKS5 proxy is started (or reused if already running) before any command logic executes

#### Scenario: Proxy started as a detached process when Tailscale is not configured

- **GIVEN** a cluster whose `state.json` has `tailscaleActive: false`
- **WHEN** any component needs to reach internal cluster services
- **THEN** a SOCKS5 proxy is started via `ssh -N -D <port> -F sshConfig control0` as a detached OS process
- **AND** its PID and port are written to `.socks5-proxy-state`

#### Scenario: Proxy reused across invocations

- **GIVEN** `.socks5-proxy-state` exists with a live PID, matching `controlIP`, and matching `sshConfig` path
- **WHEN** a new easy-db-lab invocation calls `ensureRunning()`
- **THEN** the existing SSH process is reused rather than a new one being started

#### Scenario: Stale proxy replaced without user intervention

- **GIVEN** `.socks5-proxy-state` exists but the recorded PID is no longer alive
- **WHEN** any CLI command is invoked next
- **THEN** a new SSH proxy process is started automatically and `.socks5-proxy-state` is updated

#### Scenario: Proxy skipped when Tailscale is configured

- **GIVEN** a cluster whose `state.json` has `tailscaleActive: true`
- **WHEN** any component needs to reach internal cluster services
- **THEN** no SOCKS proxy is started and connections are made directly to cluster private IPs

#### Scenario: Tailscale detection is profile-based

- **WHEN** the user runs `init`
- **THEN** `tailscaleActive` is set to `true` if and only if `tailscaleClientId` and `tailscaleClientSecret` are both configured in the user profile
- **AND** the `--no-tailscale` flag overrides this, forcing `tailscaleActive: false` regardless of credentials

#### Scenario: Proxy skipped when cluster is not provisioned

- **GIVEN** no cluster state file exists or infrastructure is not UP
- **WHEN** a CLI command is invoked
- **THEN** the SOCKS5 proxy is not started

#### Scenario: Proxy persists for session lifetime

- **GIVEN** the REPL or server is running and `tailscaleActive` is `false`
- **WHEN** the proxy is needed
- **THEN** it persists for the lifetime of the session rather than per-command

#### Scenario: Proxy port exported to shell wrappers from state file

- **GIVEN** a running cluster whose proxy state file records the active port
- **WHEN** the user sources `env.sh`
- **THEN** `SOCKS5_PROXY_PORT` is populated from the state file written by the CLI (not started by `env.sh`), so shell wrappers such as kubectl, helm, and curl use the correct port

#### Scenario: Proxy cleaned up on teardown

- **GIVEN** `.socks5-proxy-state` exists with an active PID
- **WHEN** `down` is run
- **THEN** the SSH proxy process is killed and `.socks5-proxy-state` is deleted

### Requirement: Host Discovery

The system MUST provide commands to list cluster hosts and retrieve IP addresses.

#### Scenario: List hosts

- **GIVEN** a running cluster
- **WHEN** the user lists hosts
- **THEN** all nodes are displayed with their roles and addresses.

#### Scenario: Retrieve host IP

- **GIVEN** a host alias
- **WHEN** the user requests its IP
- **THEN** the public or private IP is returned.

### Requirement: SOCKS Proxy Routes Only Cluster-Internal Traffic

The SOCKS5 proxy MUST route only cluster-internal traffic (the K3s API and other private cluster services). It MUST NOT capture traffic to public endpoints — in particular AWS SDK calls (S3, EC2, IAM, STS) MUST connect directly, out the host's normal network path, regardless of whether the proxy is running.

The system MUST NOT enable the proxy by setting the standard JVM-global `socksProxyHost`/`socksProxyPort` properties, because those route every socket the process opens through the tunnel. Instead, the active proxy port is published privately, and only the clients that need the tunnel (the Kubernetes client and the cluster HTTP client) configure the SOCKS proxy explicitly.

#### Scenario: AWS calls go direct while the proxy is running

- **GIVEN** a provisioned cluster with infrastructure UP and the SOCKS5 proxy active
- **WHEN** the CLI makes an AWS SDK call (e.g. S3 backup, EC2 describe, IAM policy update)
- **THEN** the call connects directly to the AWS endpoint and is not routed through the SSH tunnel.

#### Scenario: Cluster-internal traffic still uses the tunnel

- **GIVEN** the SOCKS5 proxy is active and Tailscale is not enabled
- **WHEN** the CLI reaches the K3s API or a private cluster service (e.g. Mimir or Loki on the control node)
- **THEN** that traffic is routed through the SOCKS proxy via explicit per-client configuration.

#### Scenario: Tailscale active means no proxy and all-direct routing

- **GIVEN** Tailscale is enabled for the cluster, so the SOCKS5 proxy is never started and the proxy port is not published
- **WHEN** the CLI reaches the K3s API, a private cluster service, or any AWS endpoint
- **THEN** every connection is direct — the K8s client and the cluster HTTP client both select no proxy, using Tailscale's private network for cluster traffic.

#### Scenario: State backup/restore works on a network that blocks the tunnel path

- **GIVEN** a network where the account S3 bucket is reachable directly from the operator's machine but the cluster tunnel cannot reach it
- **WHEN** the CLI backs up or restores cluster state to/from S3
- **THEN** the S3 traffic connects directly and succeeds, because it is never forced through the tunnel.

### Requirement: JDBC clients route through the tunnel via an in-process loopback bridge

The system MUST provide a mechanism for JDBC clients — which have no uniform native way to speak SOCKS5 — to reach cluster-private database endpoints through the existing SOCKS5 tunnel, without setting, clearing, or otherwise touching the JVM-global `socksProxyHost`/`socksProxyPort` properties.

When a SOCKS proxy port is published, the system MUST establish an in-process loopback listener that forwards each accepted connection through the existing tunnel to the target cluster node, and the JDBC client MUST connect to that loopback listener rather than to the private IP directly. The listener MUST bind to the loopback interface only, MUST reuse the existing tunnel (it MUST NOT start a new SSH process or a second tunnel), and MUST be torn down when the invoking command completes, including on failure, so that nothing survives the command.

When no SOCKS proxy port is published (Tailscale active, or no proxy running), the system MUST connect directly to the private IP with unchanged behavior and MUST NOT create a loopback listener.

#### Scenario: JDBC connects through the loopback bridge when the proxy is active
- **GIVEN** a provisioned cluster with Tailscale disabled and the SOCKS5 proxy running with its port published
- **WHEN** a `sql` query is executed against a kit's JDBC endpoint
- **THEN** the client SHALL connect to an in-process loopback listener
- **AND** the connection SHALL be forwarded through the existing SOCKS5 tunnel to the endpoint's private IP
- **AND** the query SHALL succeed

#### Scenario: Direct connection when no proxy port is published
- **WHEN** a `sql` query is executed and no SOCKS proxy port is published (Tailscale active, or no proxy)
- **THEN** the client SHALL connect directly to the endpoint's private IP
- **AND** no loopback listener SHALL be created
- **AND** the behavior SHALL be identical to the pre-existing direct-connection path

#### Scenario: Global proxy properties are never used
- **WHEN** a `sql` query routes through the loopback bridge
- **THEN** the JVM-global `socksProxyHost` and `socksProxyPort` properties SHALL NOT be set, cleared, or modified at any point
- **AND** the SOCKS proxy SHALL be scoped to the bridge's own sockets so that non-cluster traffic (including the AWS SDK) is unaffected

#### Scenario: The bridge reuses the existing tunnel and does not leak
- **WHEN** the loopback bridge is created for a command
- **THEN** it SHALL reuse the existing SSH SOCKS tunnel and SHALL NOT start a new SSH process or tunnel
- **AND** the listener, its sockets, and its threads SHALL be closed when the command completes, including on failure

#### Scenario: Tunnel unreachable surfaces as a query failure
- **GIVEN** the SOCKS5 tunnel is not reachable when a proxied `sql` connection is attempted
- **WHEN** the bridge tries to forward the connection
- **THEN** the driver SHALL surface a connection failure
- **AND** the command SHALL report it as a query error rather than reporting success

### Requirement: Local kubectl/helm invoked by kit shell steps route through the tunnel via a per-command kubeconfig proxy-url

The system MUST route the local `kubectl` and `helm` binaries invoked by kit `type: shell` steps through the existing SOCKS5 tunnel when a proxy port is published, without setting, clearing, or otherwise touching the JVM-global `socksProxyHost`/`socksProxyPort` properties.

When a SOCKS proxy port is published, the system MUST provide those shell steps a kubeconfig whose cluster entry carries a `proxy-url: socks5://127.0.0.1:<port>` so that only kubectl/helm traverse the tunnel while other tools the step runs (e.g. `aws`, `curl`) connect directly. The proxied kubeconfig MUST be a derived temporary copy — the canonical workspace kubeconfig MUST NOT be modified in place, because the in-process fabric8 client reads that same file. The temporary kubeconfig MUST be removed when the invoking command completes, including on failure.

When no SOCKS proxy port is published (Tailscale active, or no proxy running), the system MUST point the shell steps at the unmodified workspace kubeconfig, byte-for-byte identical to the prior behavior, and MUST NOT create a temporary kubeconfig.

#### Scenario: kubectl/helm are proxied when the SOCKS tunnel is published
- **GIVEN** a provisioned cluster with Tailscale disabled and the SOCKS5 proxy running with its port published
- **WHEN** a kit lifecycle phase runs a `type: shell` step that invokes `kubectl` or `helm`
- **THEN** the step's `KUBECONFIG` SHALL point at a temporary kubeconfig whose cluster entry carries `proxy-url: socks5://127.0.0.1:<published-port>`
- **AND** the canonical workspace kubeconfig SHALL remain unmodified
- **AND** the temporary kubeconfig SHALL be deleted when the command completes

#### Scenario: Direct kubeconfig when no proxy port is published
- **WHEN** a kit `type: shell` step runs and no SOCKS proxy port is published (Tailscale active, or no proxy)
- **THEN** the step's `KUBECONFIG` SHALL point at the unmodified workspace kubeconfig
- **AND** no temporary kubeconfig SHALL be created
- **AND** the behavior SHALL be identical to the pre-existing direct path

#### Scenario: Global proxy properties are never used for kubectl/helm routing
- **WHEN** kit shell steps are routed through the tunnel via the per-command kubeconfig `proxy-url`
- **THEN** the JVM-global `socksProxyHost` and `socksProxyPort` properties SHALL NOT be set, cleared, or modified at any point
- **AND** only `kubectl`/`helm` (which read the proxied kubeconfig) SHALL traverse the tunnel, leaving other tools the step runs unaffected

### Requirement: Generated SSH configuration is self-contained

The SSH configuration the system generates for a cluster MUST fully determine how the `ssh` CLI verifies host keys, and MUST NOT depend on, read from, or write to the developer's personal `~/.ssh/known_hosts` file.

Cluster instances are ephemeral and are assigned fresh host keys on every provision, while AWS recycles public IP addresses. Host-key state carried across cluster lifetimes therefore causes spurious verification failures. The generated configuration MUST behave consistently with the library SSH path used everywhere else in the system.

#### Scenario: Generated config pins the known-hosts file
- **WHEN** the system writes the cluster's SSH configuration
- **THEN** the configuration SHALL set `UserKnownHostsFile` to `/dev/null` alongside `StrictHostKeyChecking=no`

#### Scenario: Recycled public IP does not break the tunnel
- **GIVEN** a cluster node is assigned a public IP previously recorded in the developer's `~/.ssh/known_hosts` under a different host key
- **WHEN** the system establishes the SOCKS5 tunnel to that node using the generated SSH configuration
- **THEN** the tunnel SHALL be established successfully
- **AND** `ssh` SHALL NOT fail host-key verification

#### Scenario: Developer known_hosts is not modified
- **WHEN** the system connects to any cluster node using the generated SSH configuration
- **THEN** no entry SHALL be added to the developer's `~/.ssh/known_hosts`

### Requirement: Pod-network datapath (Cilium ENI native routing, selectable)
The system SHALL use Cilium in ENI IPAM native-routing mode as the default pod-network datapath, with no encapsulation. When Cilium is in use, pods SHALL receive VPC-routable IPv4 addresses allocated as secondary IPs on their node's ENIs, so cross-AZ pod-to-pod traffic is routed by the VPC without a tunnel. The CNI SHALL be selectable via `--cni=<cilium|flannel>` at init time; the default SHALL be `cilium`, and `--cni=flannel` SHALL select K3s's built-in Flannel datapath. When Cilium is selected, kube-proxy is retained (Cilium's kube-proxy replacement is not enabled). A cluster whose saved state records no CNI SHALL continue to be treated as Flannel. This requirement does not alter REQ-NET-005 (SOCKS proxy) behavior.

#### Scenario: Default provision uses Cilium ENI native routing
- **WHEN** a cluster is provisioned with no `--cni` option
- **THEN** the cluster's recorded CNI is `cilium` AND Cilium runs in ENI IPAM native-routing mode (`routing-mode: native`, no VXLAN tunnel)

#### Scenario: Flannel remains selectable
- **WHEN** a cluster is provisioned with `--cni=flannel`
- **THEN** the cluster's recorded CNI is `flannel` AND the cluster uses K3s's built-in Flannel datapath with no Cilium components installed

#### Scenario: --cni=cilium uses ENI native routing
- **WHEN** a cluster is provisioned with `--cni=cilium`
- **THEN** Cilium runs in ENI IPAM native-routing mode (`routing-mode: native`, no VXLAN tunnel) AND all worker-node K3s agents reach Ready without the API-server i/o-timeout bootstrap deadlock

#### Scenario: Cilium pods receive VPC-routable ENI IPs per AZ
- **GIVEN** a cluster provisioned with Cilium (the default, or `--cni=cilium`)
- **WHEN** the cluster is up
- **THEN** `kubectl get ciliumnode` shows ENIs with allocated IPs on each node AND each pod's IP falls within its own node's AZ subnet CIDR

#### Scenario: Cross-AZ pod-to-pod routing without a tunnel
- **GIVEN** a Cilium cluster with a pod on a node in AZ-a and a pod on a node in AZ-b
- **WHEN** the AZ-a pod connects to the AZ-b pod by its pod IP (via curl/nc and ping)
- **THEN** the connection succeeds, routed by the VPC with no encapsulation

#### Scenario: Cilium pod reaches a ClusterIP service and an external address
- **GIVEN** a Cilium cluster
- **WHEN** a pod connects to a ClusterIP service, and separately to an external URL
- **THEN** both succeed (Services via retained kube-proxy; egress via masquerade)

#### Scenario: cilium-operator on a worker node can allocate ENIs
- **GIVEN** a Cilium cluster where the cilium-operator pod is scheduled on a db/app (worker) node
- **WHEN** it requests EC2 credentials from IMDS to allocate ENIs
- **THEN** IMDS is reachable (worker nodes launch with IMDS hop-limit 2) AND ENIs are allocated so pods receive IPs

#### Scenario: OS leaves Cilium's secondary ENIs unmanaged
- **GIVEN** a node whose cilium-operator has attached a secondary ENI at runtime for pod IP allocation
- **WHEN** the interface appears (first as `eth0`, then renamed to `ens6`) and cloud-init receives the NIC hotplug event
- **THEN** cloud-init does NOT re-render `/etc/netplan/50-cloud-init.yaml` for it, because the base AMI's `/etc/cloud/cloud.cfg.d/90-easydblab-no-network-hotplug.cfg` limits `updates.network.when` to `boot-new-instance` and `boot` (a hotplug rendering would list every pod IP as a static address on `ens5` and DHCP the new ENI with its own routing tables)
- **AND** the base AMI's `/etc/systemd/network/06-cilium-eni-unmanaged.network` drop-in matches the interface by `Driver=ena` under either name (sorting ahead of cloud-init's `10-netplan-*`) and marks it `Unmanaged=yes`, so the OS does NOT DHCP it, assign it an address, or add a competing default route, while the `05-easydblab-primary.network` file that the base AMI's boot helper writes at each boot keeps the primary ENI OS-managed via DHCP, matched by MAC (the interface with `device-number` 0 in cloud-init's EC2 metadata) under whatever name the instance type gives it, such as `ens5` or `enp39s0` — so the host stays single-homed and the node's IMDS, egress, and kubelet→apiserver paths keep working
- **AND** the node's ENA interfaces keep the MTU AWS offers (9001), because Cilium's devices are pinned to `en+` (the primary is `ens5` on most instance types and `enp39s0` on i7ie.2xlarge) and `tailscale0` (MTU 1280) is not a Cilium device

#### Scenario: Cluster with no recorded CNI is treated as Flannel
- **GIVEN** a cluster whose saved state has no `cni` field
- **WHEN** the observability stack is deployed or the OTel collector ConfigMap is regenerated
- **THEN** the cluster is treated as Flannel and no Cilium scrape jobs are rendered

### Requirement: Tailscale subnet routing to db nodes works on a Cilium cluster
When the CNI is Cilium and Tailscale is enabled, `up` SHALL install on the control node (the tailnet subnet router) an nftables NAT chain (`table ip edl_tailscale`, chain `postrouting`, `type nat hook postrouting priority 90`) that masquerades packets carrying Tailscale's forward mark (`meta mark & 0x00ff0000 == 0x00040000`) leaving an `ens*` interface. The chain SHALL run ahead of iptables' POSTROUTING, because Cilium's `CILIUM_POST_nat` ACCEPTs packets to cluster nodes before `ts-postrouting` can masquerade them, and Cilium re-inserts its feeder rule first on every restart. The install SHALL be idempotent (re-running replaces the table) and boot-persistent (the `edl-tailscale-masquerade.service` oneshot unit loads `/etc/easy-db-lab/tailscale-masquerade.nft` at boot). It SHALL run over `RemoteOperationsService`, after the Cilium install, and a failure SHALL abort `up`.

#### Scenario: db nodes reachable over the tailnet
- **GIVEN** a `--cni=cilium` cluster with Tailscale enabled and the VPC subnet route approved
- **WHEN** the operator's machine connects to a db node's private IP (SSH, a kit endpoint, the node's metrics port)
- **THEN** the connection succeeds, because the forwarded packet left `ens5` with the control node's source address and the reply routes back

#### Scenario: chain survives a control node reboot and a re-run of up
- **GIVEN** the chain is installed
- **WHEN** the control node reboots, or `up` runs again
- **THEN** `nft list table ip edl_tailscale` shows exactly one `postrouting` chain with the masquerade rule

#### Scenario: not installed without Tailscale
- **GIVEN** a `--cni=cilium` cluster with Tailscale disabled
- **WHEN** `up` completes
- **THEN** no `edl_tailscale` table exists on the control node

### Requirement: No LoadBalancer wildcards on node IPs under Cilium
When the CNI is Cilium, the K3s server SHALL be started with `--disable=traefik,servicelb` in addition to `--flannel-backend=none --disable-network-policy`. K3s ServiceLB publishes every node InternalIP as a LoadBalancer ingress IP, and Cilium installs a port-0 wildcard per LoadBalancer IP that rejects every pod packet to a node IP on a non-service port, which blocks kubelet probe replies and keeps every pod in the pod network from becoming Ready. The Flannel branch SHALL keep Traefik and ServiceLB.

#### Scenario: Cilium cluster runs without Traefik and ServiceLB
- **GIVEN** a cluster provisioned with `--cni=cilium`
- **WHEN** the K3s server starts
- **THEN** no `traefik` or `svclb-*` pods exist in `kube-system`, `cilium-dbg bpf lb list` shows no `<node ip>:0/ANY [LoadBalancer]` entries, and pods in the pod network reach Ready

#### Scenario: Flannel cluster keeps the K3s add-ons
- **GIVEN** a cluster provisioned with `--cni=flannel`
- **WHEN** the K3s server starts
- **THEN** Traefik and ServiceLB are installed as before

#### Scenario: `up` is re-runnable on a Cilium cluster
- **GIVEN** a `--cni=cilium` cluster where a previous `up` installed Cilium and then failed at a later step
- **WHEN** the operator runs `up` again and the K3s server-ready hook fires
- **THEN** the hook probes the helm release (`helm status cilium -n kube-system`, wrapped so the probe itself exits 0) and, finding it present, runs `cilium upgrade` with exactly the `--set` flag list `cilium install` uses, so a changed flag converges and the hook does not fail on "cannot reuse a name that is still in use"
- **AND** the Tailscale masquerade chain is re-applied idempotently afterwards

#### Scenario: Invalid CNI value is rejected
- **WHEN** the user passes `--cni=<unsupported>`
- **THEN** init fails with an error listing the allowed values (`cilium`, `flannel`)

### Requirement: Cilium metrics are collected only on a Cilium cluster
When the cluster's CNI is Cilium, the system SHALL install Cilium with the agent and operator Prometheus endpoints enabled, and the OTel collector SHALL scrape three Cilium jobs: `cilium-agent` (each node's agent at `localhost:9962`), `hubble` (each node's Hubble metrics at `localhost:9965`), and `cilium-operator` (the single operator pod, found by Kubernetes pod discovery in `kube-system` on the `io.cilium/app=operator` label and its metrics port 9963, scraped only by the collector on the operator's own node). When the CNI is Flannel, none of these jobs SHALL be rendered. Regenerating the collector ConfigMap on a kit start or stop SHALL preserve this behavior.

#### Scenario: Cilium cluster scrapes agent, operator, and Hubble
- **GIVEN** a cluster provisioned with Cilium (the default)
- **WHEN** the observability stack is deployed
- **THEN** the `cilium install` command carries `prometheus.enabled=true` and `operator.prometheus.enabled=true`
- **AND** the OTel collector ConfigMap contains the `cilium-agent`, `hubble`, and `cilium-operator` scrape jobs
- **AND** the `cilium-operator` job uses pod discovery, not a static `localhost` target

#### Scenario: Flannel cluster renders no Cilium scrape jobs
- **GIVEN** a cluster provisioned with `--cni=flannel`
- **WHEN** the observability stack is deployed
- **THEN** the OTel collector ConfigMap contains none of `cilium-agent`, `hubble`, or `cilium-operator`

#### Scenario: Kit start keeps the Cilium scrape jobs
- **GIVEN** a Cilium cluster with the observability stack deployed
- **WHEN** a kit `start` regenerates the OTel collector ConfigMap
- **THEN** the regenerated ConfigMap still contains the three Cilium scrape jobs

### Requirement: Hubble UI is reachable as a NodePort
When the cluster's CNI is Cilium, Hubble UI SHALL be exposed as a NodePort Service on the fixed port `Constants.Cilium.HUBBLE_UI_NODE_PORT` (31234), so it is reachable at `http://<node private IP>:31234` over the tailnet or the SOCKS tunnel with no port-forward. The port SHALL not collide with any NodePort a kit declares.

#### Scenario: Hubble UI URL
- **GIVEN** a `--cni=cilium` cluster
- **WHEN** the operator opens `http://<control node private IP>:31234`
- **THEN** Hubble UI is served

### Requirement: `platform cni` reads the datapath back from the cluster
The system SHALL provide a read-only `platform cni` command. On a Cilium cluster it SHALL read the `cilium-config` ConfigMap and the `CiliumNode` objects through `kubectl` on the control node, and print the CNI mode, routing mode, IPAM mode, kube-proxy replacement, masquerade interfaces, native routing CIDR, the Hubble UI URL, and for each node its name, ENI count, subnet CIDRs, and IPs allocated, used, and available. On a Flannel cluster it SHALL print one line stating the cluster uses Flannel and exit 0. It SHALL change no cluster state.

#### Scenario: Cilium read-back
- **GIVEN** a `--cni=cilium` cluster that is up
- **WHEN** the operator runs `platform cni`
- **THEN** the output shows `Routing mode: native`, `IPAM mode: eni`, `kube-proxy replacement: false`, and one block per node with its ENI count, subnet CIDRs, and IP counts

#### Scenario: Flannel read-back
- **GIVEN** a `--cni=flannel` cluster
- **WHEN** the operator runs `platform cni`
- **THEN** the command prints one line naming Flannel, runs nothing on the control node, and exits 0

### Requirement: Cilium install is marked on the Grafana timeline
When the cluster's CNI is Cilium and the cluster runs the local observability stack, `up` SHALL post two Grafana annotations tagged `cilium` (and the global tag): `Cilium install started` at the time the install began and `Cilium install finished` at the time it completed, or `Cilium install failed: <error>` if it did not. Because Cilium installs before Grafana exists, the timestamps SHALL be recorded at install time and the annotations posted once the observability stack is up. A failure to post SHALL be reported as an error event and SHALL NOT fail `up`. A telemetry-redirect cluster has no local Grafana and SHALL post nothing.

#### Scenario: Annotations land at the install's real times
- **GIVEN** a `--cni=cilium` cluster in local telemetry mode
- **WHEN** `up` completes
- **THEN** Grafana holds a `Cilium install started` and a `Cilium install finished` annotation tagged `cilium`, timestamped when the install ran, not when the stack came up

#### Scenario: Grafana unreachable when posting
- **GIVEN** a `--cni=cilium` cluster whose Grafana rejects the annotation request
- **WHEN** `up` posts the annotations
- **THEN** `up` reports the failure on stderr and still exits successfully

### Requirement: hostPort works on a Cilium cluster
On a Cilium cluster, a pod that declares a container `hostPort` SHALL be reachable on that port at its node's private IP, exactly as on a Flannel cluster. Kits that publish a scrape or client port through `hostPort` (Trino, Presto, Flink) SHALL keep working when Cilium is the datapath. If Cilium's default install does not provide this, the system SHALL install Cilium with the `portmap` CNI plugin chained (`cni.chainingMode=portmap`), applied identically by `cilium install` and `cilium upgrade`.

#### Scenario: hostPort kit is reachable and scraped on a Cilium cluster
- **WHEN** a kit that uses `hostPort` (Flink or Presto) is installed and started on a Cilium cluster
- **THEN** the port is reachable at the node's private IP AND the kit's scrape series appear in VictoriaMetrics

#### Scenario: portmap chaining survives an upgrade
- **WHEN** portmap chaining is required and `up` re-runs `cilium upgrade` on an existing Cilium cluster
- **THEN** the upgrade carries the same `cni.chainingMode=portmap` flag as the install, so `hostPort` keeps working

### Requirement: Cluster security group permits ICMP within the VPC
The cluster security group SHALL allow ICMP of every type and code from the VPC CIDR, alongside the existing TCP and UDP rules for the VPC CIDR. Cilium's health checker probes nodes with ICMP, so without this rule a healthy Cilium cluster reports its peer nodes as unreachable. The rule SHALL NOT allow ICMP from outside the VPC. An existing identical rule SHALL be detected and not added twice, and the rule SHALL be described to the user as "all ICMP types", not as a port number.

#### Scenario: Nodes answer ping inside the VPC
- **WHEN** a cluster is provisioned
- **THEN** its security group has an ICMP rule (all types, all codes) from the VPC CIDR
- **AND** a node can ping another node's private IP, and a pod can ping another pod's IP

#### Scenario: Cilium health reaches every node
- **WHEN** a Cilium cluster is provisioned
- **THEN** `cilium-dbg status` on every node reports all cluster nodes reachable

#### Scenario: ICMP rule is described correctly
- **WHEN** the ICMP rule is added, or found to exist
- **THEN** the log line describes it as "all ICMP types", and when the rule is added the `SecurityGroupRuleConfigured` event describes it the same way

