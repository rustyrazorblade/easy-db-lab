package com.rustyrazorblade.easydblab.common

/**
 * Central location for all constants used throughout the application
 */
object Constants {
    // Container paths and directories
    object Paths {
        const val LOCAL_MOUNT = "/local"
        const val CREDENTIALS_MOUNT = "/credentials"
        const val SSH_KEY_MOUNT = "/secret.pem"
    }

    /** Default EC2 and EMR instance types. All x86, because the nodes boot the account's AMIs, which are amd64 only. */
    object InstanceTypes {
        /** Database node: 4 vCPU, 32 GiB, local NVMe. */
        const val DB = "i7i.xlarge"

        /** Application (stress) node: 8 vCPU, 16 GiB, local NVMe. */
        const val APP = "c8id.2xlarge"

        /** Control node: 4 vCPU, 16 GiB, local NVMe. */
        const val CONTROL = "m8id.xlarge"

        /** Spark (EMR) master and worker nodes. */
        const val SPARK = "m7i.xlarge"
    }

    // Kubernetes labels
    const val NODE_ORDINAL_LABEL = "easydblab.com/node-ordinal"

    /** The node label naming the node's pool (`db`, `app`, `control`), set when the node joins. */
    const val NODE_TYPE_LABEL = "type"

    /** The label on a platform local PV naming the kit instance it is for; the kit's PVCs select it. */
    const val PV_KIT_LABEL = "app.kubernetes.io/name"

    // Time-related constants
    object Time {
        const val SECONDS_PER_MINUTE = 60
        const val SECONDS_PER_HOUR = 3600L
        const val MILLIS_PER_SECOND = 1000L
        const val NANOS_PER_MICRO = 1_000L
        const val NANOS_PER_MILLI = 1_000_000L
        const val NANOS_PER_SECOND = 1_000_000_000L
        const val MILLIS_PER_MINUTE = 60_000L
        const val THREAD_SLEEP_DELAY_MS = 10L
        const val THREAD_JOIN_TIMEOUT_MS = 1000L
        const val DEFAULT_STATUS_REFRESH_SECONDS = 30L
    }

    // Retry configuration
    object Retry {
        // IAM operations: Higher retry count due to eventual consistency
        const val MAX_INSTANCE_PROFILE_RETRIES = 5

        // EC2 instance operations: Higher retry count due to eventual consistency
        // after instance creation, describeInstances may fail briefly
        const val MAX_EC2_INSTANCE_RETRIES = 5

        // Standard AWS operations (S3, EC2, EMR, etc.): 3 attempts with exponential backoff
        const val MAX_AWS_RETRIES = 3

        // Docker operations: Retry count for transient Docker API failures
        const val MAX_DOCKER_RETRIES = 3

        // Network operations: Generic retry count for network failures
        const val MAX_NETWORK_RETRIES = 3

        // Base delay for exponential backoff (1s, 2s, 4s, 8s...)
        const val EXPONENTIAL_BACKOFF_BASE_MS = 1000L

        // S3 log retrieval: Logs may take time to appear after job completion
        // 10 attempts × 3s = ~30 seconds max wait time
        const val MAX_LOG_RETRIEVAL_RETRIES = 10
        const val LOG_RETRIEVAL_RETRY_DELAY_MS = 3000L

        // VPC teardown: Retries on DependencyViolation errors during resource deletion
        // 5 attempts with exponential backoff: 5s, 10s, 20s, 40s
        const val MAX_VPC_TEARDOWN_RETRIES = 5
        const val VPC_TEARDOWN_BACKOFF_BASE_MS = 5000L
    }

    /**
     * Limits for clusters of 1,000+ nodes: how much per-node work runs at once, how EC2 calls are
     * batched so no request exceeds what the API accepts, and how long the waits that grow with
     * node count may take.
     */
    object Scale {
        /**
         * The most hosts a parallel per-host operation works on at once, and the most SSH sessions
         * the per-node bring-up pipelines hold together. One thread per host at 1,000 nodes
         * is 1,000 SSH sessions from the operator's machine.
         */
        const val HOST_CONCURRENCY = 50

        /**
         * How many hosts, nodes or instances a scale failure names before it counts the rest
         * ("a, b, and 5 more"), so a 1,000-node failure stays readable.
         */
        const val MAX_NAMED_IN_ERROR = 20

        /** The most instance IDs `DescribeInstanceStatus` accepts in one request. */
        const val DESCRIBE_INSTANCE_STATUS_BATCH = 100

        /** The most instance IDs one `DescribeInstances` request names. */
        const val DESCRIBE_INSTANCES_BATCH = 100

        /** The most instances one `RunInstances` call asks for; larger groups are split into chunks. */
        const val RUN_INSTANCES_CHUNK = 100

        /** Attempts for an EC2 call that AWS throttles (`RequestLimitExceeded`). */
        const val THROTTLE_MAX_ATTEMPTS = 8

        /** The first backoff after a throttled EC2 call; it doubles each attempt. */
        const val THROTTLE_BACKOFF_BASE_MS = 1000L

        /** The longest single backoff after a throttled EC2 call. */
        const val THROTTLE_BACKOFF_MAX_MS = 30_000L

        /** How long `up` waits for SSH on every node, however many there are. */
        const val SSH_READY_TIMEOUT_SECONDS = 600L

        /** Extra observability rollout wait per cluster node; DaemonSets roll one pod per node. */
        const val ROLLOUT_PER_NODE_SECONDS = 2L

        /**
         * Launch tag: the ordinal of the instance with launch index 0 in its RunInstances call.
         * With [ORDINAL_STRIDE_TAG] it names an instance whose `Name` tag never landed.
         */
        const val FIRST_ORDINAL_TAG = "easydblab/first-ordinal"

        /** Launch tag: how far apart the ordinals of one RunInstances call's instances are. */
        const val ORDINAL_STRIDE_TAG = "easydblab/ordinal-stride"

        /**
         * The most nodes in their join step at once: from the agent configuration until the Node
         * registers. The registration burst (Node, lease, node-password secret, CiliumNode) is
         * what saturated the datastore at 79 nodes (#1134); 16 joins 1,000 nodes in about 16 minutes.
         */
        const val JOIN_CONCURRENCY = 16

        /** Replacements one node may take, so one alias uses at most 3 instances (owner decision). */
        const val MAX_NODE_REPLACEMENTS = 2

        /** The cluster-wide replacement limit is at least this, however small the cluster. */
        const val MIN_CLUSTER_REPLACEMENTS = 3

        /**
         * The share of the nodes the cluster may replace, rounded up, when that is above
         * [MIN_CLUSTER_REPLACEMENTS]. It stops a fault every node has from replacing the whole cluster.
         */
        const val CLUSTER_REPLACEMENT_FRACTION = 0.05

        /** The pause between two attempts of one bring-up step. */
        const val STEP_RETRY_INTERVAL_SECONDS = 10L

        /**
         * How long a timed-out step attempt has to stop after its interrupt. The next attempt
         * starts only once it has, so two attempts never run together on one instance; one that
         * does not stop fails the step, and the node is replaced.
         */
        const val ATTEMPT_STOP_GRACE_SECONDS = 30L

        /**
         * How long a bring-up that is ending waits, in all, for its pipeline threads to stop. Longer
         * than [ATTEMPT_STOP_GRACE_SECONDS], since a step waits that long for its attempt first; a
         * pipeline still running after it is reported and left behind, so `up` never hangs on one.
         */
        const val PIPELINE_STOP_GRACE_SECONDS = 60L

        /** How long removing a stale Node and its node password waits for each to be gone. */
        const val NODE_CLEANUP_DELETE_WAIT_SECONDS = 60L

        /** How long the control-plane gate waits for the API server, the control node and Cilium. */
        const val GATE_TIMEOUT_SECONDS = 600L

        /** How often the control-plane gate reads its conditions. */
        const val GATE_POLL_INTERVAL_SECONDS = 5L

        /** One attempt of a node's setup step; `setup_instance.sh` installs packages and formats disks. */
        const val NODE_SETUP_TIMEOUT_SECONDS = 900L

        /** One attempt of a node's join step, from the agent configuration until its Node registers. */
        const val NODE_REGISTRATION_TIMEOUT_SECONDS = 300L

        /** How long a launched instance has to run with a public IP. */
        const val INSTANCE_RUNNING_TIMEOUT_SECONDS = 600L

        /** How long a running instance has to pass the provider's own health checks. */
        const val INSTANCE_STATUS_TIMEOUT_SECONDS = 600L

        /** How often a node's SSH readiness is probed while it boots. */
        const val SSH_PROBE_INTERVAL_SECONDS = 5L

        /** Lines of the K3s agent log a failed join's reason carries. */
        const val JOIN_LOG_LINES = 20

        /** One attempt of a node's image check. */
        const val IMAGE_CHECK_TIMEOUT_SECONDS = 120L

        /** Attempts of a node's image check that could not run, before the node is replaced. */
        const val IMAGE_CHECK_ATTEMPTS = 2

        /** One attempt of a control node step: the tunnel, the registry certificate, the K3s server, the CNI. */
        const val CONTROL_STEP_TIMEOUT_SECONDS = 900L

        /** Attempts of a control node step; the control node is never replaced. */
        const val CONTROL_STEP_ATTEMPTS = 2

        /** How long a registered node has to become Ready: its Cilium agent and image pulls. */
        const val NODE_READY_TIMEOUT_SECONDS = 600L

        /** How long a replacement waits for EC2 to report the old instance out of pending and running. */
        const val REPLACEMENT_TERMINATE_TIMEOUT_SECONDS = 600L

        /** One attempt of a node's registry TLS step. */
        const val REGISTRY_TLS_TIMEOUT_SECONDS = 120L

        /** How often the control-plane health monitor samples the API server. */
        const val HEALTH_SAMPLE_INTERVAL_SECONDS = 5L

        /**
         * A minimal `get nodes` slower than this marks the control plane unhealthy. The SOCKS tunnel
         * or Tailscale adds tens of milliseconds, so the limit sits well above that.
         */
        const val HEALTH_LATENCY_LIMIT_MS = 2000L

        /** More new APF rejections than this in one sample marks the control plane unhealthy. */
        const val HEALTH_REJECTION_LIMIT = 25L

        /** Healthy samples in a row that end an unhealthy period, so one good sample is not trusted. */
        const val HEALTH_RECOVERY_SAMPLES = 3

        /** An unhealthy control plane for this long fails `up`; `up` does not restart K3s itself. */
        const val HEALTH_UNHEALTHY_TIMEOUT_SECONDS = 900L

        /** How often `up` prints where every node is, so a long bring-up is never silent. */
        const val PROGRESS_INTERVAL_SECONDS = 15L
    }

    /**
     * The quotas and estimates `up` checks before it launches anything
     * (`services/aws/LaunchCapacityPreflight`).
     */
    object Capacity {
        /** Service Quotas service code for EC2. */
        const val EC2_SERVICE_CODE = "ec2"

        /** Service Quotas service code for VPC. */
        const val VPC_SERVICE_CODE = "vpc"

        /** "Running On-Demand Standard (A, C, D, H, I, M, R, T, Z) instances", in vCPUs. */
        const val STANDARD_VCPU_QUOTA_CODE = "L-1216C47A"

        /** "Network interfaces per Region". */
        const val NETWORK_INTERFACE_QUOTA_CODE = "L-DF5E4CA3"

        /** Addresses AWS reserves in every subnet: the first four and the last. */
        const val AWS_RESERVED_SUBNET_ADDRESSES = 5

        /**
         * The pod addresses one node is expected to take under Cilium's ENI IPAM, which gives pods
         * VPC addresses from the node's subnet. Cilium keeps 8 spare addresses allocated per node
         * (its `pre-allocate` default), and each node runs about 8 DaemonSet and system pods
         * (Cilium, the collectors, Beyla, Alloy, ebpf_exporter, Fluent Bit, kube-proxy); a kit's
         * pods come on top. Flannel pods take no VPC address.
         */
        const val POD_ADDRESSES_PER_NODE = 16
    }

    /** File names inside a cluster workspace; each resolves through `Context.workspaceFile`. */
    object Workspace {
        /** The generated OpenSSH config every ssh, scp and tunnel call reads. */
        const val SSH_CONFIG_FILE = "sshConfig"

        /** The stress environment written at provisioning and installed on every node. */
        const val STRESS_ENV_FILE = "environment.sh"

        /** The AxonOps Workbench connection file `cassandra start` reports. */
        const val AXONOPS_CONFIG_FILE = "axonops-workbench.json"

        /** The workspace script `init` extracts and `setup-instances` uploads to every node. */
        const val SETUP_INSTANCE_SCRIPT = "setup_instance.sh"

        /** The workspace directory `upload-keys` reads `.pub` files from when none is given. */
        const val AUTHORIZED_KEYS_DIR = "authorized_keys"

        /**
         * The workspace facts local to the user who made the workspace: the profile name `init` or a
         * VPC restore ran with. It is never backed up, unlike `state.json`.
         */
        const val LOCAL_STATE_FILE = "state.local.json"
    }

    // Exit codes
    object ExitCodes {
        const val ERROR = 1
    }

    // Help topics
    object Help {
        // Classpath package scanned for packaged help-topic markdown resources.
        const val RESOURCE_PACKAGE = "com.rustyrazorblade.easydblab.help"
    }

    // Network configuration
    object Network {
        const val MIN_PORT = 0
        const val MAX_PORT = 65535
        const val SSH_PORT = 22

        /** EC2 IP protocol name for ICMP security group rules. */
        const val ICMP_PROTOCOL = "icmp"

        /** EC2 port value meaning "all ICMP types/codes" when used as both fromPort and toPort. */
        const val ALL_ICMP_TYPES = -1

        /** The IPv4 CIDR that holds every address: an endpoint that allows it accepts any caller. */
        const val EVERY_ADDRESS_CIDR = "0.0.0.0/0"

        /**
         * The first service asked for the caller's public IPv4 address; it answers in plain text
         * with a trailing newline.
         */
        const val EXTERNAL_IP_URL = "https://checkip.amazonaws.com/"

        /**
         * The service asked when [EXTERNAL_IP_URL] fails or answers with something that is not an
         * IPv4 address.
         */
        const val EXTERNAL_IP_FALLBACK_URL = "https://api.ipify.org/"

        /** How long public IP detection waits to connect before it fails. */
        const val EXTERNAL_IP_CONNECT_TIMEOUT_MS = 5000

        /** How long public IP detection waits for the answer once connected before it fails. */
        const val EXTERNAL_IP_READ_TIMEOUT_MS = 10000
    }

    // HTTP Status Codes
    object HttpStatus {
        const val OK = 200
        const val NO_CONTENT = 204
        const val MULTIPLE_CHOICES = 300
        const val BAD_REQUEST = 400
        const val FORBIDDEN = 403
        const val NOT_FOUND = 404
        const val CONFLICT = 409
        const val UNPROCESSABLE_ENTITY = 422
        const val TOO_MANY_REQUESTS = 429
        const val SERVER_ERROR_MIN = 500
        const val SERVER_ERROR_MAX = 599
        const val GATEWAY_TIMEOUT = 504
        const val CLIENT_ERROR_THRESHOLD = 500 // Errors >= 500 are server errors
    }

    // Docker configuration (for local container operations)
    object Docker {
        const val FRAME_REPORTING_INTERVAL = 100

        // containerd's error when a build's content lease was deleted under it, for instance by an
        // image prune running at the same time (Docker's containerd image store). The build itself
        // is sound, and run again it succeeds.
        const val LEASE_LOST_MESSAGE = "lease does not exist"

        // The same prune race later in the unpack: the prune removed the extraction snapshot's
        // directory while a layer was being written into it, so a file the layer holds is missing.
        // Both fragments must appear in the daemon's error.
        const val LAYER_EXTRACT_FAILED_MESSAGE = "failed to extract layer"
        const val PATH_MISSING_MESSAGE = "no such file or directory"

        // The prune race when a build writes a blob: the prune removed the blob's ingest file before
        // containerd renamed it into the content store. A layer the build made fails on export, and
        // the image config fails on its commit. Each pairs with PATH_MISSING_MESSAGE.
        const val LAYER_EXPORT_FAILED_MESSAGE = "failed to export layer"
        const val CONTENT_COMMIT_FAILED_MESSAGE = "failed commit on ref"

        // What a retried build prints. The retry policy matches the daemon's error text only, so
        // the prune is the likely cause, not a known one.
        const val PRUNED_BUILD_RETRY_REASON =
            "lost its content lease, extraction snapshot or ingest file (an image prune may have run at the same time)"
    }

    // Event Bus configuration
    object EventBus {
        const val REDIS_URL_ENV_VAR = "EASY_DB_LAB_REDIS_URL"
        const val DEFAULT_CHANNEL = "easydblab-events"

        /** The Redis port used when `EASY_DB_LAB_REDIS_URL` names none. */
        const val DEFAULT_REDIS_PORT = 6379
    }

    // Environment variables
    object Environment {
        const val USER_DIR = "EASY_DB_LAB_USER_DIR"

        /** Names the active profile, over the workspace profile and the account default. */
        const val PROFILE = "EASY_DB_LAB_PROFILE"
        const val S3_BUCKET = "EASY_DB_LAB_S3_BUCKET"

        /** Names a VPC to restore the workspace from before a top-level command that is not target-less. */
        const val RESTORE_VPC = "EASY_DB_LAB_RESTORE_VPC"

        // When truthy, AMI builds leave the instance running on failure (packer -on-error=abort),
        // regardless of how the build was invoked (e.g. via profile setup, which has no flag).
        const val BUILD_KEEP_ON_FAILURE = "EASY_DB_LAB_BUILD_KEEP_ON_FAILURE"

        /**
         * The preview destinations a user turns on: a comma-separated list of destination types, or
         * `all`. Only a new-profile `profile setup` and `init` read it.
         */
        const val PREVIEW_DESTINATIONS = "EASY_DB_LAB_PREVIEW_DESTINATIONS"

        /** The [PREVIEW_DESTINATIONS] value that turns on every preview destination. */
        const val PREVIEW_DESTINATIONS_ALL = "all"
    }

    /**
     * The account compactor: an `account-compactor` pod on every cluster's control node that
     * compacts the shared observability store only while it holds the store lease.
     */
    object Compactor {
        /**
         * The static busybox the init container copies into the pod, to run the gate in the
         * distroless compactor images. It must be statically linked: musl, not the glibc build.
         */
        const val GATE_IMAGE = "busybox:1.37.0-musl"

        /** The stock multi-arch JRE image the lease container runs the agent jar with. */
        const val AGENT_IMAGE = "eclipse-temurin:21-jre"

        /** The compactor's directory on the control node's data mount: its scratch and the agent jar. */
        const val HOST_ROOT = "/mnt/db1/compactor"

        /** The agent jar in the distribution's `agents` directory, and in the image's `/agents`. */
        const val AGENT_JAR = "compactor-lease.jar"

        /**
         * The store lease's timing. A holder stops its compactors at most
         * `RENEW_DEADLINE + GATE_POLL + GATE_GRACE` (81 s) after the send of its last successful
         * renewal, and a standby takes over only after seeing one version for `TTL` (120 s) on its
         * own clock, so the two never compact at once. `LeaseTiming` refuses values that break this.
         * They reach the agent and the gate as environment variables.
         */
        object Lease {
            const val TTL_SECONDS = 120L
            const val RENEW_INTERVAL_SECONDS = 15L
            const val RENEW_DEADLINE_SECONDS = 60L
            const val STANDBY_POLL_SECONDS = 15L
            const val GATE_POLL_SECONDS = 1L
            const val GATE_GRACE_SECONDS = 20L

            /** The pod's termination grace: longer than the gate poll plus the gate grace. */
            const val TERMINATION_GRACE_SECONDS = 60L
        }
    }

    /** Values the object store port and its helpers share, whatever the provider. */
    object ObjectStorage {
        /** The MIME type a string uploaded with `ObjectStoreFiles.uploadContent` is stored as. */
        const val TEXT_CONTENT_TYPE = "text/plain"

        /** A value that starts `<scheme>://`: a URI, not a local path. The group is the scheme. */
        val URI_SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*)://")

        /** Top-level prefix for all cluster data in the account bucket */
        const val CLUSTERS_PREFIX = "clusters"

        /** Prefix for per-cluster data buckets */
        const val DATA_BUCKET_PREFIX = "easy-db-lab-data-"

        /** Maximum length for a bucket request-metrics configuration ID */
        const val MAX_METRICS_CONFIG_ID_LENGTH = 32
    }

    // Spark jobs, whatever service runs them
    object Spark {
        // The Java agent's service.name for a job is this prefix and the job's (and its step's) name
        const val SERVICE_NAME_PREFIX = "spark-"
    }

    // Image builds, whatever cloud builds them
    object ImageBuild {
        // Tag key naming the one `packer build` run a builder, its volumes, the AMI and its
        // snapshots belong to. The cleanup between attempts lists and terminates only the instances
        // that carry this build's id, so concurrent builds never touch each other's builders.
        const val BUILD_ID_TAG_KEY = "easy_db_lab_build_id"
    }

    /**
     * The observability store: the tenant every cluster belongs to, and the layout of its data in the
     * account bucket. Each backend's root sits at the top level of the bucket and is named for the
     * tool whose file format it holds. Mimir, Loki, Tempo and Pyroscope lay out their own tenant
     * directories under their root; the annotation backups carry the tenant in the path.
     */
    object Observability {
        /** Mimir's storage prefix in the account bucket; Mimir makes one directory per tenant under it. */
        const val METRICS_ROOT = "mimir"

        /** Loki's object prefix; Loki lays out its tenants' chunks and its index tables (`index/`) under it. */
        const val LOGS_ROOT = "loki"

        /** Tempo's backend prefix; Tempo makes one directory per tenant under it. */
        const val TRACES_ROOT = "tempo"

        /** The Pyroscope server's backend prefix; Pyroscope v2 lays out its own directories under it. */
        const val PROFILES_ROOT = "pyroscope"

        /** Root of the Grafana data easy-db-lab saves itself, such as the annotation backups. */
        const val GRAFANA_ROOT = "grafana"

        /** Directory of the Grafana annotation backups under [GRAFANA_ROOT]; the tenant follows it. */
        const val ANNOTATIONS_DIR = "annotations"

        /** Root of the test documents: `reports/<tenant>/<name>-<id>/`, one folder per test. */
        const val REPORTS_ROOT = "reports"

        /** The tenant of a cluster that was initialized without `--tenant`. */
        const val DEFAULT_TENANT = "default"

        /** The rule every tenant name must match; valid as a directory in every backend. */
        const val TENANT_PATTERN = "^[a-z][a-z0-9_-]{0,62}$"

        /**
         * A tenant name [TENANT_PATTERN] allows but no cluster may use: a Loki tenant named `index`
         * would put its chunks under Loki's index path.
         */
        const val RESERVED_TENANT = "index"

        /**
         * The rule every cluster name must match. The name flows raw into configuration files, Loki
         * index file names, S3 keys and metric labels, so it holds only characters all of them accept.
         */
        const val CLUSTER_NAME_PATTERN = "^[a-z][a-z0-9-]{0,39}$"

        /** The header Tempo and Pyroscope read the tenant from. */
        const val TENANT_HEADER = "X-Scope-OrgID"
    }

    // Byte-size units for human-readable sizes
    object Size {
        const val BYTES_PER_MIB = 1024L * 1024
    }

    /**
     * The OS tuning every node runs with (node-os-tuning): files packaged under [RESOURCE_DIR],
     * uploaded by node setup into [REMOTE_DIR] beside `setup_instance.sh`, which installs them.
     */
    object NodeTuning {
        /** The classpath directory that holds the tuning files. */
        const val RESOURCE_DIR = "/com/rustyrazorblade/easydblab/commands/node-tuning"

        /** Where node setup uploads them, relative to the login directory `setup_instance.sh` runs from. */
        const val REMOTE_DIR = "node-tuning"

        /** The sysctl file, which also holds the reserved ports. */
        const val SYSCTL_FILE = "60-easydblab.conf"

        /** Every file in [RESOURCE_DIR]; `setup_instance.sh` installs each one. */
        val FILES =
            listOf(
                SYSCTL_FILE,
                "90-easydblab.rules",
                "easydblab-limits.conf",
                "edl-node-tuning",
                "edl-node-tuning.service",
                "limits.conf",
                SSHD_FILE,
                "system.conf",
            )

        /** The sshd drop-in that exempts cluster-internal sources from sshd's per-source penalties. */
        const val SSHD_FILE = "sshd-easydblab.conf"

        /** The first port of the Kubernetes NodePort range. */
        const val NODE_PORT_MIN = 30000

        /** The last port of the Kubernetes NodePort range. */
        const val NODE_PORT_MAX = 32767

        /** The variable node setup passes `setup_instance.sh` the node's instance type in. */
        const val INSTANCE_TYPE_VARIABLE = "EDL_INSTANCE_TYPE"

        /**
         * The network keys of [SYSCTL_FILE] that are per network namespace and that every pod in
         * the pod network gets (pod-network-tuning). Their values are read from [SYSCTL_FILE] by
         * `PodNetworkSysctls`, never repeated here. Every `net.*` key of the file is in exactly one
         * of this list and [NOT_INJECTED_NETWORK_SYSCTLS]; PodNetworkSysctlsTest checks it.
         */
        val POD_NETWORK_SYSCTLS =
            listOf(
                "net.core.somaxconn",
                "net.ipv4.tcp_max_syn_backlog",
                "net.ipv4.tcp_rmem",
                "net.ipv4.tcp_wmem",
                "net.ipv4.tcp_keepalive_time",
                "net.ipv4.tcp_keepalive_intvl",
                "net.ipv4.tcp_keepalive_probes",
                "net.ipv4.tcp_slow_start_after_idle",
                "net.ipv4.tcp_tw_reuse",
            )

        /**
         * The network keys of [SYSCTL_FILE] pods do not get. The `net.core` ones are host-wide, so
         * they reach pods already and have no entry in a pod's `/proc/sys/net`. Pods keep the
         * kernel's port range and reserved list: the host's reserved list names host ports, not a
         * pod's own listeners (owner decision R1 of #1202).
         */
        val NOT_INJECTED_NETWORK_SYSCTLS =
            listOf(
                "net.core.netdev_max_backlog",
                "net.core.rmem_max",
                "net.core.wmem_max",
                "net.core.rps_sock_flow_entries",
                "net.ipv4.ip_local_port_range",
                "net.ipv4.ip_local_reserved_ports",
            )

        /** The name of the cluster-wide admission policy that adds [POD_NETWORK_SYSCTLS] to every pod-network pod, and of its binding. */
        const val POD_SYSCTL_POLICY_NAME = "easydblab-pod-network-sysctls"

        /** How long `up` waits for the API server to put the policy in effect. */
        const val POD_SYSCTL_POLICY_READY_SECONDS = 30L

        /** How often `up` checks whether the policy is in effect. */
        const val POD_SYSCTL_POLICY_POLL_SECONDS = 2L

        /** The namespace of the dry-run pod `up` checks the policy with; it is never created, so any namespace that exists does. */
        const val POD_SYSCTL_PROBE_NAMESPACE = "default"

        /** The dry-run pod's generateName prefix; a generated name never collides with a pod that exists. */
        const val POD_SYSCTL_PROBE_NAME_PREFIX = "easydblab-pod-sysctl-probe-"

        /** The dry-run pod's image; a dry run never pulls it. */
        const val POD_SYSCTL_PROBE_IMAGE = "busybox:1.37.0-musl"

        /** The K3s config drop-in that lets every kubelet admit [POD_NETWORK_SYSCTLS]. */
        const val KUBELET_SYSCTLS_DROP_IN = "/etc/rancher/k3s/config.yaml.d/25-kubelet-sysctls.yaml"

        // Host listeners no manifest builder names, read from `ss -tlnp` and `ss -ulnp` on a
        // running cluster's nodes. Each one is in the packaged ip_local_reserved_ports.

        /** The K3s API server. */
        const val K3S_API_PORT = 6443

        /** The K3s supervisor's API proxy. */
        const val K3S_SUPERVISOR_PORT = 6444

        /** Embedded etcd's client port. */
        const val ETCD_CLIENT_PORT = 2379

        /** Embedded etcd's peer port. */
        const val ETCD_PEER_PORT = 2380

        /** Embedded etcd's loopback client port. */
        const val ETCD_LOOPBACK_CLIENT_PORT = 2382

        /** containerd's CRI stream server. */
        const val CONTAINERD_STREAM_PORT = 10010

        /** Pyroscope's metastore Raft listener, its built-in default, which its config file does not name. */
        const val PYROSCOPE_RAFT_PORT = 9099

        /** kubelet health. */
        const val KUBELET_HEALTH_PORT = 10248

        /** kube-proxy metrics. */
        const val KUBE_PROXY_METRICS_PORT = 10249

        /** The kubelet API. */
        const val KUBELET_API_PORT = 10250

        /** The legacy scheduler port. */
        const val SCHEDULER_LEGACY_PORT = 10251

        /** The legacy controller manager port. */
        const val CONTROLLER_MANAGER_LEGACY_PORT = 10252

        /** The kubelet read-only API. */
        const val KUBELET_READ_ONLY_PORT = 10255

        /** kube-proxy health. */
        const val KUBE_PROXY_HEALTH_PORT = 10256

        /** The controller manager. */
        const val CONTROLLER_MANAGER_PORT = 10257

        /** The scheduler. */
        const val SCHEDULER_PORT = 10259

        /** Cilium's health endpoint. */
        const val CILIUM_HEALTH_PORT = 4240

        /** The Hubble server. */
        const val HUBBLE_SERVER_PORT = 4244

        /** Hubble relay. */
        const val HUBBLE_RELAY_PORT = 4245

        /** The Cilium operator's health endpoint. */
        const val CILIUM_OPERATOR_HEALTH_PORT = 9234

        /** The Cilium agent's health endpoint. */
        const val CILIUM_AGENT_HEALTH_PORT = 9878

        /** The Cilium agent's local Envoy health endpoint. */
        const val CILIUM_ENVOY_HEALTH_PORT = 9879

        /** The Cilium agent's pprof endpoint. */
        const val CILIUM_AGENT_PPROF_PORT = 9890

        /** The Cilium operator's pprof endpoint. */
        const val CILIUM_OPERATOR_PPROF_PORT = 9891

        /** Cassandra's internode storage port. */
        const val CASSANDRA_STORAGE_PORT = 7000

        /** Cassandra's TLS internode storage port. */
        const val CASSANDRA_TLS_STORAGE_PORT = 7001

        /** Cassandra's JMX port. */
        const val CASSANDRA_JMX_PORT = 7199

        /** Cassandra's native protocol port. */
        const val CASSANDRA_NATIVE_PORT = 9042

        /** Cassandra's TLS native protocol port. */
        const val CASSANDRA_TLS_NATIVE_PORT = 9142

        /**
         * The UDP port flannel's VXLAN backend binds when it creates flannel.1, on every node of a
         * cluster whose CNI is flannel (`init --cni=flannel`).
         */
        const val FLANNEL_VXLAN_PORT = 8472

        /** tailscaled's WireGuard UDP port, on every node that joins the tailnet. */
        const val TAILSCALE_WIREGUARD_PORT = 41641

        /**
         * Every host listener no manifest builder names: K3s, its embedded etcd and containerd, the
         * kubelet and kube-proxy, the Cilium agent and Hubble, Pyroscope's built-in Raft default,
         * the database on db nodes, the stress metrics endpoint, flannel's VXLAN socket, and
         * Tailscale. Each is reserved in
         * [SYSCTL_FILE]; NodeTuningReservedPortsTest checks it.
         */
        val HOST_SERVICE_PORTS =
            setOf(
                K3S_API_PORT,
                K3S_SUPERVISOR_PORT,
                ETCD_CLIENT_PORT,
                ETCD_PEER_PORT,
                K3s.ETCD_METRICS_PORT,
                ETCD_LOOPBACK_CLIENT_PORT,
                CONTAINERD_STREAM_PORT,
                PYROSCOPE_RAFT_PORT,
                KUBELET_HEALTH_PORT,
                KUBE_PROXY_METRICS_PORT,
                KUBELET_API_PORT,
                SCHEDULER_LEGACY_PORT,
                CONTROLLER_MANAGER_LEGACY_PORT,
                KUBELET_READ_ONLY_PORT,
                KUBE_PROXY_HEALTH_PORT,
                CONTROLLER_MANAGER_PORT,
                SCHEDULER_PORT,
                CILIUM_HEALTH_PORT,
                HUBBLE_SERVER_PORT,
                HUBBLE_RELAY_PORT,
                CILIUM_OPERATOR_HEALTH_PORT,
                CILIUM_AGENT_HEALTH_PORT,
                CILIUM_ENVOY_HEALTH_PORT,
                CILIUM_AGENT_PPROF_PORT,
                CILIUM_OPERATOR_PPROF_PORT,
                Cilium.AGENT_METRICS_PORT,
                Cilium.OPERATOR_METRICS_PORT,
                Cilium.HUBBLE_METRICS_PORT,
                CASSANDRA_STORAGE_PORT,
                CASSANDRA_TLS_STORAGE_PORT,
                CASSANDRA_JMX_PORT,
                CASSANDRA_NATIVE_PORT,
                CASSANDRA_TLS_NATIVE_PORT,
                Stress.PROMETHEUS_PORT,
                FLANNEL_VXLAN_PORT,
                TAILSCALE_WIREGUARD_PORT,
            )
    }

    // Configuration file paths
    object ConfigPaths {
        // Local config files
        const val CASSANDRA_PATCH_FILE = "cassandra.patch.yaml"

        // The profile, written owner-only under the active profile directory
        const val PROFILE_FILE = "profile.yaml"

        // Held while a process reads, changes and writes the profile file
        const val PROFILE_LOCK_FILE = "profile.yaml.lock"

        // The profile file of earlier releases: read once to convert it, never written or deleted
        const val PROFILE_SETTINGS_FILE = "settings.yaml"

        // The POSIX mode of the profile file: it holds credentials, so only its owner reads it
        const val PROFILE_FILE_MODE = "rw-------"

        // The key that names a destination's or a credential's type in the profile file
        const val PROFILE_TYPE_KEY = "type"

        // A key name from profile.yaml is shown in an error only when it looks like a short identifier;
        // anything else could be a pasted secret, so the error says "an unknown key" instead. The limit
        // is 24 characters: the longest known key, "secretAccessKey", is 15, and a 40-character AWS
        // secret access key with a leading letter and no "+"/"/" must not pass as an identifier.
        const val PROFILE_SHOWN_KEY_PATTERN = "^[A-Za-z][A-Za-z0-9_]{0,23}$"

        // Stands for a map entry's key in an unknown key's path: the key is file text and could be a secret
        const val PROFILE_MAP_KEY_SEGMENT = "<key>"

        // The profile key pair's private key, written owner-only under the active profile directory
        const val PROFILE_SSH_KEY_FILE = "secret.pem"

        // The easy-db-lab user directory's name under the home directory, when EASY_DB_LAB_USER_DIR is unset
        const val USER_DIR_NAME = ".easy-db-lab"

        // The directory under the user directory that holds one directory per profile
        const val PROFILES_DIR = "profiles"

        // The account default profile's name, one line in the user directory; `profile use --global` writes it
        const val DEFAULT_PROFILE_FILE = "default-profile"

        // The profile used when no command option, variable, workspace or account default names one
        const val BUILT_IN_PROFILE = "default"

        // The most characters of a value from a profile file that a message quotes
        const val PROFILE_QUOTED_VALUE_MAX = 64

        // A profile name is one directory under profiles/: the kit name characters
        val PROFILE_NAME_PATTERN = Regex("^[a-zA-Z0-9][a-zA-Z0-9_-]*$")
    }

    // K3s configuration
    object K3s {
        const val REMOTE_KUBECONFIG = "/etc/rancher/k3s/k3s.yaml"
        const val LOCAL_KUBECONFIG = "kubeconfig"
        const val NODE_TOKEN_PATH = "/var/lib/rancher/k3s/server/node-token"
        const val DEFAULT_SERVER_URL = "https://127.0.0.1:6443"

        /** The embedded etcd's plain-HTTP metrics port on the control node, and its scrape job name. */
        const val ETCD_METRICS_PORT = 2381
        const val ETCD_JOB_NAME = "k3s-etcd"

        /**
         * The pod range K3s hands node CIDRs out of (`--cluster-cidr`). K3s's default,
         * 10.42.0.0/16 with a /24 per node, runs out at 256 nodes: under Flannel a node with no
         * pod CIDR never gets pod networking, and under Cilium ENI IPAM (which ignores node CIDRs)
         * the node IPAM controller reports `CIDRNotAvailable` for every node past it. A /12 holds
         * 4,096 /24s. It and [SERVICE_CIDR] are kept out of every VPC block `up` picks or
         * `init --cidr` accepts, so they never overlap a cluster's 10.X.0.0/16 VPC.
         */
        const val CLUSTER_CIDR = "10.224.0.0/12"

        /** The ClusterIP range (`--service-cidr`); cluster DNS takes its tenth address. */
        const val SERVICE_CIDR = "10.240.0.0/16"

        /** The node CIDR size the controller manager carves out of [CLUSTER_CIDR], one per node. */
        const val NODE_CIDR_MASK_SIZE = 24
    }

    // The helm and kubectl seam (services/ClusterTooling.kt)
    object ClusterTooling {
        /** How helm and kubectl spell the file argument that reads stdin (`apply -f -`, `--values -`). */
        const val STDIN_ARGUMENT = "-"

        /** The characters Go's `regexp.QuoteMeta` escapes; helm compiles `helm list -f` with Go's `regexp`. */
        const val HELM_REGEX_METACHARACTERS = "\\.+*?()|[]{}^$"
    }

    /**
     * The workspace kubeconfig of a cluster the provider manages, which `up` mints for a
     * ServiceAccount from the provider's short-lived bootstrap token (`ServiceAccountKubeconfig`).
     */
    object Kubernetes {
        private const val BOOTSTRAP_MINUTES = 5L
        private const val NODES_READY_MINUTES = 10L
        private const val POLL_SECONDS = 5L

        /** How long `up` keeps retrying an API it cannot resolve or connect to yet; a new endpoint's DNS can lag. */
        val BOOTSTRAP_TIMEOUT: java.time.Duration = java.time.Duration.ofMinutes(BOOTSTRAP_MINUTES)

        /** How long `up` waits for the ServiceAccount's token Secret to be filled in. */
        val TOKEN_TIMEOUT: java.time.Duration = java.time.Duration.ofMinutes(2)

        /** How long `up` waits for every node to be `Ready` after the kubeconfig is written. */
        val NODES_READY_TIMEOUT: java.time.Duration = java.time.Duration.ofMinutes(NODES_READY_MINUTES)

        /** How often each of those waits looks again. */
        val POLL_INTERVAL: java.time.Duration = java.time.Duration.ofSeconds(POLL_SECONDS)

        /** The namespace of the ServiceAccount and its token Secret. */
        const val ADMIN_NAMESPACE = "kube-system"

        /** The ServiceAccount the workspace kubeconfig authenticates as, and its ClusterRoleBinding. */
        const val ADMIN_SERVICE_ACCOUNT = "easy-db-lab-admin"

        /** The `kubernetes.io/service-account-token` Secret that holds the ServiceAccount's token. */
        const val ADMIN_TOKEN_SECRET = "easy-db-lab-admin-token"

        /** The ClusterRole the ServiceAccount is bound to. */
        const val ADMIN_CLUSTER_ROLE = "cluster-admin"

        /** The server-side apply field manager, so a second `up` updates the same fields and is a no-op. */
        const val FIELD_MANAGER = "easy-db-lab"

        /** The Secret annotation that names the ServiceAccount whose token the cluster writes into it. */
        const val SERVICE_ACCOUNT_NAME_ANNOTATION = "kubernetes.io/service-account.name"

        /** The Secret type the cluster fills with a ServiceAccount's token. */
        const val SERVICE_ACCOUNT_TOKEN_TYPE = "kubernetes.io/service-account-token"

        /** The well-known node label that holds the instance type. */
        const val INSTANCE_TYPE_LABEL = "node.kubernetes.io/instance-type"

        /** The well-known node label that holds the zone. */
        const val ZONE_LABEL = "topology.kubernetes.io/zone"

        /** The cluster, user and context name in the workspace kubeconfig. */
        const val KUBECONFIG_ENTRY = "easy-db-lab"
    }

    // K8s observability configuration
    object K8s {
        const val NAMESPACE = "default"

        /** The pod phase of a pod whose containers have started (`status.phase`). */
        const val POD_PHASE_RUNNING = "Running"

        /** The label every workload carries to name itself; its Deployment selector matches on it. */
        const val APP_NAME_LABEL = "app.kubernetes.io/name"

        /** The node label (and toleration key) that marks the control node. */
        const val CONTROL_PLANE_LABEL = "node-role.kubernetes.io/control-plane"

        /** The DNS policy a pod on the host network needs to keep resolving cluster service names. */
        const val HOST_NETWORK_DNS_POLICY = "ClusterFirstWithHostNet"

        const val MANIFEST_DIR = "k8s"
        const val LOCAL_STORAGE_CLASS = "local-storage"
        const val LOCAL_STORAGE_WFC_CLASS = "local-storage-wfc"
        const val GRAFANA_PORT = 3000
        const val S3MANAGER_PORT = 8080
        const val REGISTRY_PORT = 5000
        const val TEMPO_PORT = 3200
        const val PYROSCOPE_PORT = 4040

        /** Container waiting reasons that mean the kubelet cannot pull the image; retrying does not fix them. */
        val IMAGE_PULL_FAILURE_REASONS = setOf("ErrImagePull", "ImagePullBackOff", "InvalidImageName")

        /** Tempo's `app.kubernetes.io/name` label; the collector finds the Tempo pod by it. */
        const val TEMPO_APP_LABEL = "tempo"

        /** The OTel collector's DaemonSet name and `app.kubernetes.io/name` label. */
        const val OTEL_COLLECTOR_APP_LABEL = "otel-collector"

        /** The Pyroscope server's `app.kubernetes.io/name` label; the collector finds its pod by it. */
        const val PYROSCOPE_APP_LABEL = "pyroscope"

        /** Mimir's `app.kubernetes.io/name` label and Service name; the collector finds its pod by it. */
        const val MIMIR_APP_LABEL = "mimir"

        /** Mimir's HTTP port: remote write (`/api/v1/push`), PromQL (`/prometheus`), `/ingester/shutdown`. */
        const val MIMIR_HTTP_PORT = 9009

        /** Mimir's gRPC port; not Tempo's 9096 or Pyroscope's 9095, since all share the control node's network. */
        const val MIMIR_GRPC_PORT = 9097

        /** Mimir's gossip listener, bound to loopback; Pyroscope holds the default 7946. */
        const val MIMIR_MEMBERLIST_PORT = 7947

        /** The memcached sidecar in the Mimir pod, on the control node's loopback: Mimir's caches. */
        const val MIMIR_MEMCACHED_PORT = 11211

        /** The memcached sidecar's image, a released version. */
        const val MIMIR_MEMCACHED_IMAGE = "memcached:1.6.34-alpine"

        /** Loki's `app.kubernetes.io/name` label and Service name; the collector finds its pod by it. */
        const val LOKI_APP_LABEL = "loki"

        /** Loki's HTTP port: OTLP push (`/otlp`), LogQL (`/loki/api/v1`), `/ingester/shutdown`. */
        const val LOKI_HTTP_PORT = 3100

        /** Loki's gRPC port; clear of Pyroscope's 9095, Tempo's 9096 and Mimir's 9097 on the control node. */
        const val LOKI_GRPC_PORT = 9098
        const val BEYLA_METRICS_PORT = 9400
        const val EBPF_EXPORTER_METRICS_PORT = 9435
        const val OTEL_GRPC_PORT = 4317
        const val OTEL_HTTP_PORT = 4318
        const val OTEL_HEALTH_PORT = 13133
        const val TEMPO_OTLP_GRPC_PORT = 4320
        const val TEMPO_OTLP_HTTP_PORT = 4321

        // Jaeger Thrift Compact (UDP) — used by TiDB's OpenTracing reporter to export traces
        // via the OTel Collector Jaeger receiver, since TiDB v8.5.x has no native OTel support.
        const val JAEGER_THRIFT_COMPACT_PORT = 6831
        const val CLEANUP_JOB_TTL_SECONDS = 300

        // Max time `up` waits for every observability pod in the `default` namespace to reach Ready
        // after the stack is applied. Generous because Grafana plugin installs and first-boot image
        // pulls are slow; the wait is fail-fast on CrashLoopBackOff/ImagePullBackOff, so a broken
        // stack aborts well before this ceiling.
        const val OBSERVABILITY_READY_TIMEOUT_SECONDS = 300
        const val DB_MOUNT_PATH = "/mnt/db1"

        // Labels used by the metrics registry system.
        // OtelManifestBuilder reads ConfigMaps with WORKLOAD_METRICS_LABEL=true.
        // MetricsRegistryService writes both labels; deregister deletes by both.
        const val WORKLOAD_METRICS_LABEL = "easydblab.com/workload-metrics"
        const val KIT_LABEL = "easydblab.com/kit"

        /** Pod-template annotation carrying a hash of the ConfigMaps a workload reads; see ConfigHashAnnotator. */
        const val CONFIG_HASH_ANNOTATION = "easydblab.com/config-hash"

        /** The Node condition the kubelet keeps True while the node can run pods. */
        const val NODE_READY_CONDITION = "Ready"

        /** The status of a Kubernetes condition that holds. */
        const val CONDITION_TRUE = "True"

        /** The label the DaemonSet controller puts on each pod: the DaemonSet generation it was made from. */
        const val POD_TEMPLATE_GENERATION_LABEL = "pod-template-generation"

        /**
         * The DaemonSet annotation holding the generation of its current pod template; the controller
         * copies it into [POD_TEMPLATE_GENERATION_LABEL]. Unlike `metadata.generation` it does not move
         * on a spec change outside the template, such as the update strategy.
         */
        const val DAEMONSET_TEMPLATE_GENERATION_ANNOTATION = "deprecated.daemonset.template.generation"

        /**
         * At most this many nodes are read for each pending DaemonSet on each rollout look, for its pods
         * that are not Ready, so a fresh rollout on a large cluster does not read every node on every
         * poll. Each look reads on, by node name, from where the last one stopped. A node is read once per
         * look however many DaemonSets ask for it.
         */
        const val ROLLOUT_NODE_CHECKS_PER_LOOK = 20

        /**
         * How long a node's Ready condition must have been False or Unknown before a DaemonSet pod on it
         * blocks a rollout. A node that is still joining, or misses one heartbeat, recovers within it.
         */
        const val ROLLOUT_NODE_NOT_READY_GRACE_SECONDS = 60L

        /**
         * How many restarts a container in CrashLoopBackOff must have before it blocks a rollout. The
         * kubelet reports CrashLoopBackOff after the first crash, and a pod may crash once or twice while
         * a dependency (a backend Service, a lease) comes up; three crashes is a loop. Every other
         * terminal reason, such as an image pull failure, blocks at once.
         *
         * `restartCount` counts over the life of the pod, not of one wait. A pod that crashed three
         * times under an earlier rollout and is still current blocks at its next CrashLoopBackOff, even
         * if a dependency it needed has since come up. That is deliberate: no per-wait baseline is
         * kept, because one would stop a pod that is already crash-looping from a previous bad rollout,
         * the main case, from failing the wait fast.
         */
        const val ROLLOUT_CRASH_LOOP_MIN_RESTARTS = 3

        /** The waiting reason the kubelet gives a container it is restarting after crashes. */
        const val CRASH_LOOP_BACK_OFF = "CrashLoopBackOff"

        /**
         * The label the DaemonSet controller puts on each pod and on each of its ControllerRevisions:
         * the hash of the template the pod was made from.
         */
        const val CONTROLLER_REVISION_HASH_LABEL = "controller-revision-hash"

        /** At most this many of a workload's unready pods are listed when a rollout wait times out. */
        const val ROLLOUT_UNREADY_PODS_LISTED_PER_WORKLOAD = 5

        /** The annotation the Deployment controller keeps on a Deployment and its ReplicaSets: the revision. */
        const val DEPLOYMENT_REVISION_ANNOTATION = "deployment.kubernetes.io/revision"
    }

    // Kit configuration
    object Kit {
        const val CONFIG_FILE = "kit.yaml"

        private const val POSTGRES_NODE_PORT_FIRST = 30432
        private const val POSTGRES_NODE_PORT_LAST = 30434
        private const val METRICS_NODE_PORT_FIRST = 30987
        private const val METRICS_NODE_PORT_LAST = 30989

        /** The postgres NodePorts the extensions registry's kits use; POSTGRES_PORT may replace any of them. */
        val DEFAULT_POSTGRES_NODE_PORTS = POSTGRES_NODE_PORT_FIRST..POSTGRES_NODE_PORT_LAST

        /** The metrics NodePorts the extensions registry's kits use; METRICS_PORT may replace any of them. */
        val DEFAULT_METRICS_NODE_PORTS = METRICS_NODE_PORT_FIRST..METRICS_NODE_PORT_LAST

        // Lifecycle phase names
        const val PHASE_INSTALL = "install"
        const val PHASE_START = "start"
        const val PHASE_STOP = "stop"
        const val PHASE_UNINSTALL = "uninstall"
        const val PHASE_BACKUP = "backup"
        const val PHASE_RESTORE = "restore"

        /** Lines of a failed shell step's output repeated in its failure report. */
        const val SHELL_STEP_OUTPUT_TAIL_LINES = 20

        // File written by kit install to record the resolved arg values; read by subsequent
        // phases (start, stop, etc.) so they use the installed values instead of kit defaults.
        const val RESOLVED_ARGS_FILE = "kit-resolved-args.env"

        /** The variable that holds the absolute path of the workspace's kit shell library, for every kit process. */
        const val LIBRARY_ENV = "EDL_KIT_LIB"

        // After the stop of a kit that declares a runtime, how often and how many times to look for its
        // pods before reporting the stop incomplete: 2s x 150 = 5 minutes, enough for a
        // StatefulSet's or operator's cascading delete plus each pod's termination grace period.
        val STOP_WAIT_POLL_INTERVAL: java.time.Duration = java.time.Duration.ofSeconds(2)
        const val STOP_WAIT_MAX_POLLS = 150

        val SHELL_VAR_PATTERN = Regex("""\$\{(\w+)}""")

        /** How a kit arg default names a storage contract variable, such as `${STORE_PREFIX}data`. */
        const val STORE_VAR_REFERENCE = "\${STORE_"

        /** A kit name is a directory name under the workspace: letters, digits, `-` and `_`, never leading with a dash. */
        val NAME_PATTERN = Regex("^[a-zA-Z0-9][a-zA-Z0-9_-]*$")

        /**
         * An installed kit's instance name names K8s objects and a Helm release, so it is a DNS-1123
         * label: lowercase letters, digits and `-`, starting with a letter and ending with a letter or digit.
         */
        val INSTANCE_NAME_PATTERN = Regex("^[a-z]([a-z0-9-]*[a-z0-9])?$")

        /** Helm refuses a release name longer than this, so an instance name is no longer. */
        const val INSTANCE_NAME_MAX_LENGTH = 53

        /** The variable prefix of a kit-ref arg that sets none; its arg also names the instance directory. */
        const val DEFAULT_KIT_REF_PREFIX = "TARGET"

        /** A kit-ref arg's variable prefix: an upper-case letter, then upper-case letters and digits. */
        val KIT_REF_PREFIX_PATTERN = Regex("^[A-Z][A-Z0-9]*$")

        /** Prefixes a kit-ref arg may not use, because the kit runner already sets variables under them. */
        val RESERVED_KIT_REF_PREFIXES = setOf("STORE", "KIT", "CLUSTER")
    }

    // YACE (Yet Another CloudWatch Exporter) configuration
    object Yace {
        const val IMAGE = "quay.io/prometheuscommunity/yet-another-cloudwatch-exporter:v0.63.0"
        const val PORT = 5001
        const val CONFIGMAP_NAME = "yace-config"
        const val DEPLOYMENT_NAME = "yace"
    }

    // Cilium CNI (the default; `init --cni=flannel` opts out; see CiliumService and PlatformCni)
    object Cilium {
        const val VERSION = "1.19.4"
        const val NAMESPACE = "kube-system"

        /** The operator Deployment the control-plane gate waits on. */
        const val OPERATOR_DEPLOYMENT = "cilium-operator"

        /**
         * The CRDs the Cilium agent waits for before it starts, at [VERSION] with the flags
         * `CiliumService` installs: `agentCRDResourceNames()` in `pkg/k8s/synced/crd.go`. The
         * control-plane gate lets no agent join until each one is Established. A [VERSION] bump
         * MUST re-read that function and update this list; a stale entry makes the gate time out
         * naming it, never let an agent through early.
         */
        val REQUIRED_CRDS =
            listOf(
                "ciliumidentities.cilium.io",
                "ciliumpodippools.cilium.io",
                "ciliumendpoints.cilium.io",
                "ciliumnodes.cilium.io",
                "ciliumnetworkpolicies.cilium.io",
                "ciliumclusterwidenetworkpolicies.cilium.io",
                "ciliumcidrgroups.cilium.io",
                "ciliumloadbalancerippools.cilium.io",
                "ciliuml2announcementpolicies.cilium.io",
            )

        // The agent and the operator both run hostNetwork, so their metrics ports are node ports.
        // The agent is a DaemonSet: every collector scrapes its own node's agent at localhost.
        // The operator runs on exactly one node, so it is discovered through pod SD instead.
        const val AGENT_METRICS_PORT = 9962
        const val OPERATOR_METRICS_PORT = 9963
        const val HUBBLE_METRICS_PORT = 9965

        // Pod label the Cilium chart stamps on the operator Deployment's pods.
        const val OPERATOR_POD_LABEL = "io.cilium/app"
        const val OPERATOR_POD_LABEL_VALUE = "operator"

        // Hubble UI is exposed as a NodePort so it is reachable at <node private IP>:<port> over
        // the tailnet or the SOCKS tunnel with no port-forward. Chosen outside every NodePort a kit
        // declares (grep `nodePort` under kits/ before changing it).
        const val HUBBLE_UI_NODE_PORT = 31234

        // Name of the ConfigMap the Cilium chart renders its effective agent configuration into.
        const val CONFIG_MAP_NAME = "cilium-config"

        // Tag on the Grafana annotations that mark the Cilium install window.
        const val ANNOTATION_TAG = "cilium"

        // The node fixes packer/base/install/configure_cilium_eni_networkd.sh bakes into the base
        // AMI: the boot unit and script that write the primary ENI's networkd file under /run (it
        // matches the IMDS primary MAC, so it is never baked), the unmanaged rule for every other ENA
        // link, the cloud-init no-hotplug setting, and the cloud-init setting that stops the Ec2
        // datasource from running DHCP on every non-primary NIC at boot. A node launched from an older
        // AMI lacks them, and its primary ENI or Cilium's runtime-attached ENIs then take the node off
        // the network.
        // `up` checks for them before installing Cilium.
        val NODE_FIX_FILES =
            listOf(
                "/etc/systemd/system/edl-primary-eni-network.service",
                "/usr/local/sbin/edl-primary-eni-network",
                "/etc/systemd/network/06-cilium-eni-unmanaged.network",
                "/etc/cloud/cloud.cfg.d/90-easydblab-no-network-hotplug.cfg",
                "/etc/cloud/cloud.cfg.d/91-easydblab-ec2-primary-nic-only.cfg",
            )
    }

    // kube-state-metrics (K8s object state as Prometheus metrics, scraped by the OTel collector)
    object KubeStateMetrics {
        const val IMAGE = "registry.k8s.io/kube-state-metrics/kube-state-metrics:v2.20.0"
        const val NAME = "kube-state-metrics"
        const val METRICS_PORT = 8080
        const val TELEMETRY_PORT = 8081
    }

    // OTel Java Agent configuration (for EMR Spark JVMs)
    object OtelJavaAgent {
        const val VERSION = "2.31.1"
        const val DOWNLOAD_URL =
            "https://github.com/open-telemetry/opentelemetry-java-instrumentation/releases/download/v$VERSION/opentelemetry-javaagent.jar"
        const val INSTALL_PATH = "/opt/otel/opentelemetry-javaagent.jar"
    }

    // OTel Collector version: the cluster DaemonSet, the stress-job sidecar, and the EMR binary.
    object OtelCollector {
        const val VERSION = "0.161.0"
        const val DOWNLOAD_URL =
            "https://github.com/open-telemetry/opentelemetry-collector-releases/releases/download/v$VERSION/otelcol-contrib_${VERSION}_linux_amd64.tar.gz"
        const val INSTALL_PATH = "/opt/otel/otelcol-contrib"
        const val CONFIG_PATH = "/opt/otel/config.yaml"
        const val SERVICE_NAME = "otel-collector"
    }

    // Pyroscope Java Agent configuration (for EMR Spark JVMs)
    //
    // Cassandra nodes no longer use this agent — they profile at runtime with async-profiler, see
    // ProfilingConstants. The remaining JVM workloads (EMR/Spark, Trino, the sidecar, stress) still
    // do, and they install the jar at two different paths: EMR bootstraps it to /opt/pyroscope,
    // while the node AMI installs it to /usr/local/pyroscope (hostPath-mounted into stress pods by
    // StressJobService). The name says EMR so one constant cannot be mistaken for both.
    object PyroscopeJavaAgent {
        const val VERSION = "2.3.0"
        const val DOWNLOAD_URL =
            "https://github.com/grafana/pyroscope-java/releases/download/v$VERSION/pyroscope.jar"
        const val EMR_INSTALL_PATH = "/opt/pyroscope/pyroscope.jar"

        /**
         * `pyroscope.ingest.max.tries`: a negative value retries an upload without limit, so a
         * Pyroscope outage or restart does not drop profiles (issue 991). The default, 8 tries
         * with 1s-30s backoff, gave up within about two minutes.
         */
        const val INGEST_MAX_TRIES = -1

        /**
         * `pyroscope.push.queue.capacity`: snapshots the agent holds while it cannot upload. One
         * snapshot is taken every 10s, so 360 is an hour, Mimir's and the collectors' window. When
         * full the agent drops the oldest. The default is 8, about 80 seconds. The queue is in the
         * profiled JVM's heap: measured on a Cassandra stress JVM, a queued snapshot holds about
         * 0.17 MB, so a full queue there is about 62 MB, inside the owner's 256 MB budget. The size
         * depends on the workload; a synthetic load with many stacks measured 5 to 15 MB a snapshot,
         * so other JVMs (kits, Spark, the sidecar) can hold far more during a long outage.
         */
        const val PUSH_QUEUE_CAPACITY = 360

        /**
         * The profile label every Java-agent sender adds, as `k=v` for `pyroscope.labels`: the agent
         * profiles with async-profiler, so its data is told apart from Alloy's `profiler=ebpf`.
         * `edl_patch_pyroscope` in `edl-kit-lib.sh` writes the same label.
         */
        const val PROFILER_LABEL = "profiler=asprof"

        /**
         * The pod label whose value Alloy's eBPF profiler takes as the pod's `service_name`. A pod
         * that runs the agent sets it to the agent's application name, so both profilers name the
         * pod alike. `edl_patch_pyroscope` and `process-names.alloy` use the same key.
         */
        const val PROFILE_SERVICE_POD_LABEL = "easydblab/profile-service"

        /**
         * What the agent profiles and how it sends it, the same for every JVM the tool attaches it
         * to: JFR format, CPU samples, an allocation sample every 512 KB and locks held 10ms or more.
         * `edl_pyroscope_opts` in `edl-kit-lib.sh` repeats them, and `TemplateVariablesTest` checks it.
         */
        val PROFILER_FLAGS: List<String> =
            listOf(
                "-Dpyroscope.format=jfr",
                "-Dpyroscope.profiler.event=cpu",
                "-Dpyroscope.profiler.alloc=512k",
                "-Dpyroscope.profiler.lock=10ms",
            )

        /** [INGEST_MAX_TRIES] and [PUSH_QUEUE_CAPACITY] as JVM flags, for every JVM the tool attaches the agent to. */
        val OUTAGE_FLAGS: List<String> =
            listOf(
                "-Dpyroscope.ingest.max.tries=$INGEST_MAX_TRIES",
                "-Dpyroscope.push.queue.capacity=$PUSH_QUEUE_CAPACITY",
            )
    }

    // Probe timings for the in-cluster Pyroscope 2.x server.
    //
    // Pyroscope 2.3.1 answers /ready with 503 through two fixed waits that run back to back. First the
    // metastore's min_ready_duration, 15 s (pkg/metastore/metastore.go:50, checked at :292). Then the
    // segment writer's, which the single binary overrides to 30 s (pkg/pyroscope/pyroscope.go:371).
    // They add rather than overlap: the /ready handler returns at the first component that is not
    // ready (pkg/pyroscope/pyroscope.go:893-911), and the segment writer's dskit lifecycler starts its
    // 30 s count only on its first passing check (dskit ring/lifecycler.go:271-277). Measured from
    // container start: 48 s on a fresh data directory, 47 s on a restart over existing data. The
    // Pyroscope 1.x liveness probe (30 s delay, then 3 x 15 s) killed it during that window.
    // config.yaml now sets both waits to 0s, because each one is also a wait at shutdown, during
    // which Pyroscope refuses every push with an answer the Java agent does not retry (issue 991).
    // With them off, /ready passed 18 s after container start; the budget below is kept as is.
    object PyroscopeProbes {
        /** How often the startup probe polls /ready while the server comes up. */
        const val STARTUP_PERIOD_SECONDS = 5

        /**
         * Startup probe failures allowed: 36 x 5 s = 180 s, 3.75x the measured 48 s, for a control
         * node that is also starting the rest of the observability stack. Liveness and readiness
         * do not run until this probe has passed, so neither needs an initial delay.
         */
        const val STARTUP_FAILURE_THRESHOLD = 36

        /**
         * Liveness polls /ready once startup has passed. Pyroscope 2.3.1 documents no separate
         * liveness endpoint (its Helm chart sets only a /ready readiness probe), and past startup
         * /ready carries no timed wait: the segment writer's readiness latches and the metastore's
         * min-ready clock is set once.
         */
        const val LIVENESS_PERIOD_SECONDS = 15

        /** How often readiness polls /ready once startup has passed. */
        const val READINESS_PERIOD_SECONDS = 10
    }

    // Cassandra node configuration
    object Cassandra {
        /** UID of the cassandra OS user — must match the cassandra-sidecar container image */
        const val USER_ID = 999L

        /**
         * Owner of Cassandra's directory on the data mount, as `setup_instance.sh` sets it. Cassandra
         * runs as this user and creates its data, commitlog and log directories inside it.
         */
        const val DATA_DIR_OWNER = "cassandra:cassandra"

        /** Mode of Cassandra's directory on the data mount: what `setup_instance.sh`'s `sudo mkdir` gives. */
        const val DATA_DIR_MODE = "755"

        /**
         * Cassandra's log directory inside its data directory. The otel-collector mounts it as a
         * hostPath, so `cleanup` empties it and never deletes it.
         */
        const val LOGS_DIR_NAME = "logs"

        /** Owner `setup_instance.sh` gives the stress output directory, which the login user writes. */
        const val STRESS_DIR_OWNER = "ubuntu:ubuntu"

        /** Owner of a directory `setup_instance.sh` makes after its `chown -R`, and leaves as root's. */
        const val ROOT_OWNER = "root:root"

        /** Mode `setup_instance.sh` gives a directory that every user writes (`artifacts`, `tmp`). */
        const val SHARED_DIR_MODE = "777"

        /** Python version cqlsh runs under when a version declares none */
        const val DEFAULT_PYTHON_VERSION = "3.11.9"

        /** Where Apache releases are downloaded first: the CDN, which carries only current releases. */
        const val ASF_DLCDN_BASE = "https://dlcdn.apache.org/cassandra"

        /** Every Apache release ever made; its index page is the release list, and the fallback download. */
        const val ASF_ARCHIVE_BASE = "https://archive.apache.org/dist/cassandra"

        /** The GitHub release of cassandra-builds that holds the nightly branch builds. */
        const val CASSANDRA_BUILDS_RELEASE_API =
            "https://api.github.com/repos/rustyrazorblade/cassandra-builds/releases/tags/nightly"

        /** Connect timeout for the public version sources (ASF, GitHub). */
        const val SOURCE_CONNECT_TIMEOUT_SECONDS = 10L

        /** Read timeout for the public version sources; the ASF index page is about 30 KB. */
        const val SOURCE_READ_TIMEOUT_SECONDS = 30L

        /** Profile subdirectory that caches the ASF and cassandra-builds lists. */
        const val SOURCE_CACHE_DIR = "cassandra-sources"

        /** Node-side directory easy-db-lab writes its own configuration into. */
        const val NODE_CONFIG_DIR = "/etc/easy-db-lab"

        /** Where a db node holds its installed versions, one directory each, plus the `current` link. */
        const val INSTALL_DIR = "/usr/local/cassandra"

        /**
         * JMX Metric Insight rules the OTel Java agent reads on each Cassandra node.
         *
         * The file is a classpath resource, extracted into the cluster workspace by `init` and
         * uploaded by `setup-instances`. `cassandra.in.sh` names the same path in
         * `-Dotel.jmx.config`, so the two must not drift.
         *
         * It is the agent's only rule source: no built-in target is selected, so every metric
         * name the dashboards query is pinned in this repo.
         */
        const val JMX_RULES_FILE = "cassandra-jmx-rules.yaml"

        /** Where [JMX_RULES_FILE] lands on a Cassandra node. */
        const val JMX_RULES_PATH = "$NODE_CONFIG_DIR/$JMX_RULES_FILE"

        /**
         * How long `status` waits for any db host to report the live Cassandra version over SSH.
         * A host that does not answer cannot delay the report past this; the report then shows the
         * cached version.
         */
        const val LIVE_VERSION_PROBE_TIMEOUT_SECONDS = 15L
    }

    // Cassandra stress testing configuration
    object Stress {
        const val NAMESPACE = "default"
        const val IMAGE = "ghcr.io/apache/cassandra-easy-stress:latest"
        const val LABEL_KEY = "app.kubernetes.io/name"
        const val LABEL_VALUE = "cassandra-easy-stress"

        /** The label that tells a stress run (`cassandra stress start`) from a short-lived command job. */
        const val ROLE_LABEL_KEY = "easydblab/role"

        /** [ROLE_LABEL_KEY] on the jobs and pods of a stress run; `metrics stream` watches only these. */
        const val ROLE_RUN = "stress-run"

        /** [ROLE_LABEL_KEY] on the short-lived command jobs (`stress list`, `fields`, `info`). */
        const val ROLE_COMMAND = "stress-command"
        const val DEFAULT_CASSANDRA_PORT = 9042
        const val PROMETHEUS_PORT = 9500

        /**
         * The width of the stress metrics port window, starting at [PROMETHEUS_PORT]. Each run takes
         * the next port in it, wrapping, so every run binds a port node tuning reserves. Run N and
         * run N+100 on one node therefore share a port, and so the same `instance` label in metrics.
         */
        const val PROMETHEUS_PORT_COUNT = 100

        /**
         * The share of stress requests the OpenTelemetry agent traces. At 100% a stress job sent
         * 5,000 spans/s, and Tempo used about 1.5 of the control node's 4 cores to take them in.
         * Span-metric request rates for cassandra-easy-stress therefore read at this ratio.
         */
        const val TRACE_SAMPLE_RATIO = "0.01"
    }

    /** Loki, the logs backend. */
    object Loki {
        /** The `source` stream label of the Grafana annotations mirrored into Loki. */
        const val ANNOTATION_SOURCE = "annotation"

        /**
         * The `logs query --source` value for Cassandra's application logs. They arrive only over
         * OTLP from the Java agent, so it selects [CASSANDRA_SERVICE_NAME], not a `source` label.
         */
        const val CASSANDRA_SOURCE = "cassandra"

        /** The `service_name` the Cassandra JVM's Java agent logs under (`-Dotel.service.name`). */
        const val CASSANDRA_SERVICE_NAME = "cassandra"

        /** Loki refuses an entry older than this many hours (`reject_old_samples_max_age` in `loki.yaml`). */
        const val MAX_ENTRY_AGE_HOURS = 8760L

        /** Loki refuses an entry more than this many hours in the future (`creation_grace_period` in `loki.yaml`). */
        const val MAX_ENTRY_AHEAD_HOURS = 24L

        /** How far inside Loki's window an entry must fall to be pushed, so the clock between the tool and Loki cannot tip it out. */
        const val ENTRY_WINDOW_MARGIN_MINUTES = 1L

        /**
         * Age beyond which a pushed entry may be outside the store look-back. Loki answers an entry
         * from its ingester only within the store look-back (`query_store_max_look_back_period`,
         * which Loki computes from `max_chunk_age` 1h and the index resync settings: 1h29m with our
         * `loki.yaml`, and Loki refuses to raise it on S3); an older unflushed entry is invisible
         * until its chunk is flushed. 1h is `max_chunk_age`, safely inside that look-back, so the
         * mirror flushes whenever an entry might be outside it.
         */
        const val STORE_LOOK_BACK_FLUSH_HOURS = 1L

        /** How many times the mirror looks for a flushed backdated annotation before it fails. */
        const val QUERYABLE_LOOKS = 60

        /** Seconds between two looks for a flushed backdated annotation. */
        const val QUERYABLE_INTERVAL_SECONDS = 1L
    }

    /** The `tracing` commands and the trace readers. */
    object Tracing {
        /** How many traces `tracing search` prints when `--limit` is not given. */
        const val DEFAULT_LIMIT = 20

        /** The read a Tempo or Mimir `BackendReadException` names in its message: `Tempo search timed out`. */
        const val BACKEND_READ = "search"

        /**
         * How many traces each `tracing search --sort duration` search asks Tempo for, and the
         * largest `--limit` that sort takes: the slowest are picked from this sample.
         */
        const val DURATION_SORT_SAMPLE = 500

        /**
         * The largest `tracing aggregate --limit`: the exemplar retry names every shown group
         * without an exemplar in one GET, so the groups shown are capped as `--sort duration` caps traces.
         */
        const val MAX_AGGREGATE_GROUPS = 500

        /**
         * How many times `--limit` spans the second `--sort duration` floor needs above it, and the
         * first floor too when `--errors` or `--attr` narrow the search past what span metrics count.
         */
        const val DURATION_FLOOR_HEADROOM = 10

        /** How many matched spans Tempo returns per spanset (`spss`); the hosts column reads them. */
        const val SPANS_PER_SPANSET = 3

        /** Seconds behind [SEARCH_TIMEOUT]. */
        const val SEARCH_TIMEOUT_SECONDS = 130L

        /**
         * How long a trace search waits for its answer. It is above Tempo's own 2m search timeouts
         * (`tempo.yaml`), so a long scan ends with Tempo's error, not ours.
         */
        val SEARCH_TIMEOUT: java.time.Duration = java.time.Duration.ofSeconds(SEARCH_TIMEOUT_SECONDS)

        /**
         * How long a span-metrics query waits for Mimir. It is above Mimir's 2m querier default,
         * so a long query ends with Mimir's own error, not ours.
         */
        val METRICS_TIMEOUT: java.time.Duration = java.time.Duration.ofSeconds(SEARCH_TIMEOUT_SECONDS)

        /** How often the collector flushes span metrics to Mimir. */
        val SPAN_METRICS_FLUSH_INTERVAL: java.time.Duration = java.time.Duration.ofSeconds(15)

        /** The footer sentence of `tracing services` and `tracing aggregate`: what a span count means. */
        const val SPAN_COUNT_NOTE =
            "Counts are spans sent, not requests: a producer may sample its traces (the stress job sends 1% of requests)."

        /**
         * The shortest window span metrics are counted over: the collector flushes them every 15 s,
         * so a shorter window may hold one sample or none.
         */
        val MIN_METRICS_WINDOW: java.time.Duration = java.time.Duration.ofMinutes(1)

        /** Minutes the printed `tracing get` window reaches before a trace starts and after it ends. */
        const val GET_HINT_MARGIN_MINUTES = 5L

        /** The `schema` field of `tracing search --json`. */
        const val SEARCH_JSON_SCHEMA = "tracing.search.v1"

        /** The `schema` field of `tracing services --json`. */
        const val SERVICES_JSON_SCHEMA = "tracing.services.v1"

        /** The `schema` field of `tracing aggregate --json`. */
        const val AGGREGATE_JSON_SCHEMA = "tracing.aggregate.v1"

        /** How many operations of a service `tracing services` prints before `+N more`. */
        const val TOP_OPERATIONS = 10

        /** The `schema` field of `tracing get --json`. */
        const val GET_JSON_SCHEMA = "tracing.get.v1"

        /**
         * The names the collector's span-metrics connector gives its Mimir series, labels and
         * values. The readers build their PromQL and read results from these, so a rename in the
         * collector config shows up here once.
         */
        object SpanMetrics {
            /** The duration histogram's cumulative buckets, in milliseconds. */
            const val BUCKET_METRIC = "traces_spanmetrics_duration_milliseconds_bucket"

            /** The cluster the span came from. */
            const val CLUSTER_LABEL = "cluster"

            /** The label that is empty on series the collector counted itself, not a generator's. */
            const val SOURCE_LABEL = "source"
            const val SERVICE_LABEL = "service_name"
            const val SPAN_NAME_LABEL = "span_name"
            const val HOST_LABEL = "host_name"
            const val STATUS_CODE_LABEL = "status_code"
            const val HTTP_METHOD_LABEL = "http_method"
            const val HTTP_ROUTE_LABEL = "http_route"
            const val HTTP_STATUS_CODE_LABEL = "http_status_code"
            const val DB_SYSTEM_LABEL = "db_system"

            /** A histogram bucket's upper bound. */
            const val LE_LABEL = "le"

            /** The `le` of the bucket that holds every span. */
            const val POSITIVE_INFINITY_LABEL = "+Inf"

            /** The `status_code` of a span that failed. */
            const val STATUS_CODE_ERROR = "STATUS_CODE_ERROR"
        }
    }

    /** How a read from an observability backend (Tempo, Mimir, Pyroscope) reports what came back. */
    object BackendRead {
        /** What a failure prints for a backend error whose body was empty. */
        const val EMPTY_BODY = "(empty body)"

        /**
         * The most characters of a body's first line a failure prints: a one-line JSON answer can
         * be megabytes, and the excerpt only has to show what kind of body it was.
         */
        const val EXCERPT_CHARS = 200
    }

    /** The `profiling` read commands, which read Pyroscope's query API on the control node. */
    object ProfilingQuery {
        /** Seconds behind [READ_TIMEOUT]. */
        const val READ_TIMEOUT_SECONDS = 150L

        /**
         * How long a profile read waits for its answer. It is above Pyroscope's 2m query timeout and
         * the 2m15s write timeout it runs with (`configuration/pyroscope/config.yaml`), so a long read ends with
         * Pyroscope's error, not ours.
         */
        val READ_TIMEOUT: java.time.Duration = java.time.Duration.ofSeconds(READ_TIMEOUT_SECONDS)

        /** How many hosts of a service `profiling services` prints before `+N`. */
        const val HOSTS_SHOWN = 5

        /** The `schema` field of `profiling services --json`. */
        const val SERVICES_JSON_SCHEMA = "profiling.services.v1"

        /** The read a Pyroscope `BackendReadException` names in its message: `Pyroscope query timed out`. */
        const val BACKEND_READ = "query"

        /** A Prometheus label name, the only label name a profile filter may hold. */
        val LABEL_NAME = Regex("[a-zA-Z_][a-zA-Z0-9_]*")

        /** What `profiling services` prints in `PROFILERS` for profiles with no `profiler` label. */
        const val UNLABELLED_PROFILER = "unknown"
    }

    /** The `metrics stream` cycle. */
    object LiveMetrics {
        /** Seconds between two cycle ticks of `metrics stream`; fixed, not configurable. */
        const val COLLECTION_INTERVAL_SECONDS = 5L

        /** The entity of a value summed across the cluster. */
        const val CLUSTER_ENTITY = "cluster"

        /** The entity of the lowest per-node p99 above 0. */
        const val CLUSTER_MIN_ENTITY = "cluster.min"

        /** The entity of the highest per-node p99. */
        const val CLUSTER_MAX_ENTITY = "cluster.max"

        /** The PromQL range of every rate the stream computes. */
        const val RATE_WINDOW = "1m"

        /** Divides the JMX rules' microsecond latencies into the dashboards' milliseconds. */
        const val MICROS_PER_MILLI = 1000

        /**
         * A gauge series whose newest sample is this old or older drops out of the stream.  A live
         * series is at most about 15 s old (5 s agent export plus up to 10 s collector batch), so 30 s
         * never drops a live node, and a stopped JVM drops out well before Mimir's 5-minute lookback.
         */
        const val GAUGE_MAX_AGE_SECONDS = 30
    }

    // Grafana configuration
    object Grafana {
        /**
         * Path, relative to the dashboard tree root, of the core dashboard Grafana opens on
         * (`GF_DASHBOARDS_DEFAULT_HOME_DASHBOARD_PATH`). The catalog fails unless exactly this
         * path is present; the same file name in another folder does not count.
         */
        const val HOME_DASHBOARD_PATH = "infrastructure/system-overview.json"

        /**
         * Tag auto-applied to every GLOBAL (unscoped) annotation created via `grafana annotate`, in
         * addition to any operator-supplied tags. The core dashboards' annotation query filters on
         * this tag so global markers render on their timelines. Scoped annotations
         * (`--dashboard`/`--panel`) are NOT auto-tagged; they render on their target dashboard. See
         * design in `openspec/changes/issue-939`.
         */
        const val GLOBAL_ANNOTATION_TAG = "easydblab"

        /**
         * The `limit` sent on `GET /api/annotations` when backing up annotations. Grafana defaults
         * this to 100 and gives no pagination cursor, so a backup that relied on the default would
         * silently capture at most 100 annotations. The fetch asks for this high explicit limit
         * instead, and fails loudly if the response fills it exactly, rather than reporting a
         * truncated capture as a complete backup. See design in `openspec/changes/issue-939`.
         */
        const val ANNOTATION_FETCH_LIMIT = 5000

        /** Grafana refuses a datasource UID longer than this. */
        const val MAX_UID_LENGTH = 40

        /**
         * How far before the panel's time range a Tempo datasource's trace-by-ID lookup starts, and
         * how far after it the lookup ends (`jsonData.traceQuery`; Grafana subtracts the start shift
         * and adds the end shift). Every lookup then carries a window, so Tempo reads only the blocks
         * that overlap it instead of every block the tenant ever wrote. An hour on each side finds a
         * trace of up to an hour that only touches the range, such as one opened from a log line
         * near the range's edge, while a lookup reads at most two more hours of blocks.
         */
        const val TRACE_QUERY_TIME_SHIFT = "1h"

        /**
         * The environment variable that sets `disable_sanitize_html`. Grafana reads the setting from
         * `[panels]`, so a Text panel keeps the documents iframe only when this is `true`.
         */
        const val DISABLE_SANITIZE_HTML_ENV = "GF_PANELS_DISABLE_SANITIZE_HTML"

        /**
         * The uids of the provisioned datasources. Dashboards, links between datasources and the
         * annotation queries name a datasource by its uid, so these are part of every dashboard.
         */
        object DatasourceUid {
            const val MIMIR = "mimir"
            const val LOKI = "loki"
            const val TEMPO = "tempo"
            const val PYROSCOPE = "pyroscope"
        }

        /**
         * The test documents Grafana shows: a read-only web server on the control node's host
         * network, and the signing proxy it forwards to, bound to loopback. 8081 is the image
         * renderer's.
         */
        object Documents {
            /** Host port of the read-only documents web server, reachable from the browser like Grafana. */
            const val WEB_PORT = 3080

            /** Loopback port of the `aws-sigv4-proxy` that signs the web server's S3 requests. */
            const val PROXY_PORT = 3081

            /** The signing proxy, a released version. */
            const val SIGV4_PROXY_IMAGE = "public.ecr.aws/aws-observability/aws-sigv4-proxy:1.13"

            /** The read-only web server, a released stable nginx that runs as a non-root user. */
            const val WEB_SERVER_IMAGE = "nginxinc/nginx-unprivileged:1.30.5-alpine"
        }
    }

    /** The workspace's cluster state file (`state.json`) and the lock its writers share. */
    object ClusterStateFile {
        /**
         * The lock file beside `state.json`. Every change to the state holds an exclusive lock on it
         * while it reads the file, applies the change and renames the new file into place, so two
         * commands in one workspace never lose each other's changes.
         */
        const val LOCK_FILE = "state.json.lock"

        /**
         * How long a change waits for another process to release [LOCK_FILE]. A change holds the lock
         * only for its read, apply and rename, a few milliseconds, so a wait this long means the holder
         * is stuck, and the change fails rather than hang.
         */
        val LOCK_TIMEOUT: java.time.Duration = java.time.Duration.ofSeconds(LOCK_TIMEOUT_SECONDS)

        /** How long a change sleeps between tries for [LOCK_FILE] held by another process. */
        val LOCK_RETRY_INTERVAL: java.time.Duration = java.time.Duration.ofMillis(LOCK_RETRY_INTERVAL_MILLIS)

        /**
         * The prefix of the temporary directory a VPC restore reads the backed-up `state.json` into,
         * outside the workspace, so its location is checked before anything is written there.
         */
        const val RESTORE_STAGING_PREFIX = "easy-db-lab-restore-"

        private const val LOCK_TIMEOUT_SECONDS = 30L
        private const val LOCK_RETRY_INTERVAL_MILLIS = 20L
    }

    // Proxy configuration
    object Proxy {
        /**
         * JVM system property used to publish the active SOCKS5 proxy port to the clients that need
         * the tunnel (fabric8 K8s, OkHttp). Deliberately NOT the standard `socksProxyHost`/
         * `socksProxyPort`: setting those makes java.net route every socket (including the AWS SDK)
         * through the tunnel. This private name carries only the port, so cluster clients can opt in
         * explicitly while AWS and all other traffic stays direct.
         */
        const val PORT_PROPERTY = "easydblab.socks5Port"

        /**
         * The address the SOCKS5 tunnel listens on, `ssh -D 127.0.0.1:<port>`, and the one every client
         * of the tunnel connects to. It is IPv4 loopback only, never `localhost`: an ssh that also
         * listened on `::1` keeps running with only that address bound when another process holds
         * 127.0.0.1 on the port, and a client of `localhost` could then reach that other process.
         */
        const val TUNNEL_LISTEN_ADDRESS = "127.0.0.1"

        /**
         * The sourceable file in the workspace that holds the proxy state shell-side tools read: the
         * tool wrappers in `bin/`, the tunnel script and `env.sh`. The CLI writes only the keys
         * `ProxyConstants.ENV_NETWORK_MODE`, `ENV_SOCKS_PORT` and `ENV_SOCKS_PID` (in the `proxy` package),
         * one `KEY=value` line each, so no shell code ever parses JSON. A file from an earlier release
         * holds `ENV_TAILSCALE_ACTIVE` in place of the mode.
         */
        const val ENV_FILE = ".socks5-proxy.env"

        /**
         * The lock file beside [ENV_FILE]. Every update of the env file holds an exclusive lock on it
         * while it reads, changes and replaces the file, so two CLI processes never lose each other's keys.
         */
        const val ENV_LOCK_FILE = ".socks5-proxy.env.lock"

        /**
         * The workspace file every CLI process holds an exclusive lock on while it checks, reuses,
         * starts and records the SOCKS5 tunnel, or stops it. Concurrent commands in one workspace then
         * take turns, and the later ones reuse the tunnel the first recorded (issue #1367).
         */
        const val TUNNEL_LOCK_FILE = ".socks5-proxy.lock"

        /**
         * The wire id of the direct network mode, for the one place that cannot name
         * `configuration.NetworkMode`: the `Proxy.TunnelNotNeeded` event text.
         */
        const val NETWORK_MODE_DIRECT = "direct"

        /** The wire id of the Tailscale network mode, for the same reason as [NETWORK_MODE_DIRECT]. */
        const val NETWORK_MODE_TAILSCALE = "tailscale"

        /** The wire id of the SOCKS network mode, kept beside the other two so all three are in one place. */
        const val NETWORK_MODE_SOCKS = "socks"

        /**
         * How many times a SOCKS5 proxy start launches `ssh -D`, each on a freshly selected port,
         * when the previous attempt died because its local port was already bound. Two workspaces
         * starting a proxy at the same moment can both find the same port free; the loser's ssh
         * exits with "cannot listen to port" and the next attempt picks another port.
         */
        const val PORT_BIND_MAX_ATTEMPTS = 3

        /** Pause between those attempts, long enough for the winning ssh to hold its port. */
        const val PORT_BIND_RETRY_INTERVAL_MS = 100L

        /**
         * How many times, 500ms apart, a fresh SOCKS tunnel is probed before it counts as failed,
         * when ssh dials the node directly: about 5s, and a direct tunnel is up in well under one.
         */
        const val DIRECT_TUNNEL_VERIFY_ATTEMPTS = 10

        /**
         * The same budget under the `ssm` SSH transport: about 30s. ssh first waits on
         * `aws ssm start-session` (CLI start-up, the StartSession call, the plugin's WebSocket) and
         * then runs key exchange and auth through it, which takes several seconds. The loop returns
         * on the first success and stops the moment ssh dies, so the longer budget costs time only
         * when a live ssh never produces a tunnel.
         */
        const val SSM_TUNNEL_VERIFY_ATTEMPTS = 60
    }

    // Tailscale VPN configuration
    object Tailscale {
        const val OAUTH_TOKEN_ENDPOINT = "https://api.tailscale.com/api/v2/oauth/token"
        const val AUTH_KEYS_ENDPOINT = "https://api.tailscale.com/api/v2/tailnet/-/keys"

        /** Device endpoint; `DELETE {DEVICE_ENDPOINT}/{nodeId}` removes a device from the tailnet. */
        const val DEVICE_ENDPOINT = "https://api.tailscale.com/api/v2/device"

        /** OAuth scope a client needs to delete devices, named in the error when it lacks it. */
        const val DEVICES_SCOPE = "devices:core"

        /** OAuth scope a client needs to create the control node's auth key in `tailscale start`. */
        const val AUTH_KEYS_SCOPE = "auth_keys"
        const val CONNECTION_TIMEOUT_SECONDS = 30L
        const val READ_TIMEOUT_SECONDS = 30L
        const val AUTH_KEY_EXPIRY_SECONDS = 604800
        const val DAEMON_STARTUP_DELAY_MS = 2000L
        const val DEFAULT_DEVICE_TAG = "tag:easy-db-lab"
        const val STATUS_TIMEOUT_SECONDS = 5L

        /**
         * sysctl drop-in that turns on IP forwarding on the control node. A subnet router needs
         * it, and `tailscale up --advertise-routes` checks it: without it Tailscale warns that
         * subnet routing will not work. It is written before `tailscale up`, not left to K3s,
         * which enables forwarding only once it starts, after Tailscale has authenticated.
         */
        const val IP_FORWARDING_SYSCTL_FILE = "/etc/sysctl.d/99-tailscale.conf"

        /** How long to wait for the local `tailscale status` process before killing it. */
        const val LOCAL_STATUS_TIMEOUT_SECONDS = 5L

        /**
         * Connect timeout for one attempt of the pre-K3s probe of the control node over the
         * tailnet. Short by design: the target is already listening, so anything slower than a
         * local network round-trip means the route is not there yet.
         */
        const val REACHABILITY_TIMEOUT_MS = 2000

        /**
         * How many times `up` probes the control node over the tailnet before it gives up, and
         * how long it waits between probes. The subnet route the control node advertises takes a
         * while to reach this machine after `tailscale up`, so `up` waits for it: 24 attempts at
         * 5 seconds is about two minutes.
         */
        const val REACHABILITY_MAX_ATTEMPTS = 24
        const val REACHABILITY_RETRY_INTERVAL_MS = 5000L

        /** `BackendState` the Tailscale client reports when it is logged in and routing. */
        const val BACKEND_STATE_RUNNING = "Running"

        /** Stand-in `BackendState` for a client whose status could not be read at all. */
        const val BACKEND_STATE_UNKNOWN = "unknown"

        /** Stand-in `BackendState` for a `tailscale status` that never returned. */
        const val BACKEND_STATE_TIMED_OUT = "timed out"
    }

    // Raw output of commands run on cluster nodes, printed through NodeOutput
    object NodeOutput {
        /** Lines of a node's recent output kept for its failure report. */
        const val TAIL_LINES = 30

        /** Bytes after which a line with no newline is emitted anyway, so it never grows without bound. */
        const val MAX_LINE_BYTES = 8192

        /**
         * How far back from a hard cut a URL's `://` is looked for, so the URL moves whole to the
         * next piece and its credential can still be redacted.
         */
        const val URL_CARRY_BYTES = 512

        /**
         * How long an interrupted command still waits for its queued output to print. A console
         * that is stalled (a paused terminal) must not hold an abandoned worker forever.
         */
        val INTERRUPTED_DRAIN_WAIT: java.time.Duration = java.time.Duration.ofSeconds(INTERRUPTED_DRAIN_WAIT_SECONDS)

        /** [INTERRUPTED_DRAIN_WAIT] in seconds. */
        const val INTERRUPTED_DRAIN_WAIT_SECONDS = 5L

        /** Name of the thread that prints one remote command's output lines. */
        const val DRAIN_THREAD_NAME = "ssh-output"

        /** Characters of a line kept in a node's tail; the console still prints the whole line. */
        const val TAIL_ENTRY_CHARS = 512

        /** Ends a tail entry that was cut to [TAIL_ENTRY_CHARS]. */
        const val TAIL_ENTRY_ELLIPSIS = "…"

        /** Marks a tail entry that came from stderr. */
        const val TAIL_STDERR_PREFIX = "stderr: "
    }

    // OpenSSH options the generated sshConfig sets for every SSH transport
    object Ssh {
        /** Name prefix of the platform threads a virtual thread's SSH calls run on (`ssh/PlatformThreadCall`). */
        const val CALL_THREAD_NAME = "ssh-call"

        /** Name prefix of a file staged in the login directory by `installFile` before it is moved into place. */
        const val INSTALL_STAGING_PREFIX = "edl-staged-"

        /** The file modes `installFile` accepts: octal digits as `chmod` takes them (`0644`, `755`). */
        const val FILE_MODE_PATTERN = "[0-7]{3,4}"

        /**
         * How long an interrupted remote command gets to end after each signal (`ssh/ChannelRemoteExec`):
         * after `INT`, before `KILL` is sent, and after `KILL`, before the channel is closed.
         */
        const val INTERRUPT_SIGNAL_GRACE_SECONDS = 2L

        /**
         * ssh keepalive interval for every host, direct or over SSM: well inside Session Manager's
         * 20-minute idle timeout, and short enough that a tunnel whose connection died is noticed.
         */
        const val KEEPALIVE_INTERVAL_SECONDS = 30

        /** Unanswered keepalives before ssh gives up on a dropped connection (about 90s at the interval above). */
        const val KEEPALIVE_COUNT_MAX = 3

        /**
         * OpenSSH's ConnectTimeout in the generated sshConfig, for every transport. Keepalives start
         * only after authentication, so this bounds the wait for the server's banner, ProxyCommand
         * included (verified on OpenSSH 9.6 and 10.3); it does not bound key exchange once the banner
         * has arrived. It matches [Ssm.SSH_AUTH_TIMEOUT_SECONDS].
         */
        const val CONNECT_TIMEOUT_SECONDS = 30

        /** The personal OpenSSH config `ssh` reads first without `-F`; the generated sshConfig includes it for other hosts. */
        const val PERSONAL_CONFIG = "~/.ssh/config"

        /** The system OpenSSH config `ssh` reads after the personal one without `-F`. */
        const val SYSTEM_CONFIG = "/etc/ssh/ssh_config"
    }

    /**
     * The workspace tool wrappers: one packaged POSIX script written into `<workspace>/bin/` once per
     * wrapped tool. Each copy picks its tool from its own file name and routes it through the SOCKS
     * tunnel recorded in [Proxy.ENV_FILE], so kit shell steps, hooks and `env.sh` shells all reach the
     * cluster the same way.
     */
    object ToolWrappers {
        /** The workspace directory the wrappers are written to. */
        const val DIRECTORY = "bin"

        /** The marker file that says a `bin/` directory holds easy-db-lab's wrappers. */
        const val MARKER = ".easy-db-lab-tool-wrappers"

        /** The packaged wrapper script. */
        const val RESOURCE = "/com/rustyrazorblade/easydblab/configuration/tool-wrapper.sh"

        /** The tools whose wrapper routes them to the cluster's private network: the SOCKS tunnel or Tailscale. */
        val TOOLS = listOf("kubectl", "helm", "cilium", "curl", "skopeo", "k9s")

        /**
         * The tools whose wrapper reaches the nodes over SSH with the workspace `sshConfig`, and leaves the
         * proxy variables and `KUBECONFIG` alone.
         */
        val SSH_TOOLS = listOf("ssh", "scp", "sftp", "rsync")

        /** Every tool that gets a wrapper in `bin/`; the names are also the wrapper file names. */
        val WRAPPED_TOOLS = TOOLS + SSH_TOOLS

        /** The tunnel script written into `bin/` with the wrappers, which keeps the SOCKS tunnel's ssh running. */
        const val TUNNEL_SCRIPT = "edl-socks-tunnel"

        /**
         * The shell the CLI runs [TUNNEL_SCRIPT] with, `/bin/sh <script>`, instead of exec'ing it: macOS
         * scans the first exec of a new or rewritten executable, and a shell reads the script as data.
         */
        const val TUNNEL_SHELL = "/bin/sh"

        /** The packaged tunnel script. */
        const val TUNNEL_RESOURCE = "/com/rustyrazorblade/easydblab/configuration/edl-socks-tunnel.sh"

        /** The shared kit shell library written into `bin/` once, and never rewritten, which kit scripts source. */
        const val KIT_LIBRARY = "edl-kit-lib.sh"

        /** The packaged kit shell library; outside `kits/`, so the built-in kit scan never lists it as a kit. */
        const val KIT_LIBRARY_RESOURCE = "/com/rustyrazorblade/easydblab/configuration/edl-kit-lib.sh"
    }

    // Container Registry configuration
    object Registry {
        /** Default registry port */
        const val PORT = 5000

        /** Directory on control node where TLS certificates are stored */
        const val CERT_DIR = "/opt/registry/certs"

        /** Key of the CA certificate in the account bucket, where the nodes' copies come from */
        const val CERT_STORE_KEY = "registry/ca.crt"

        /** containerd's per-registry certificate directory on every node */
        const val NODE_CERTS_DIR = "/etc/containerd/certs.d"
    }

    // VPC and tagging configuration
    object Vpc {
        /** Default VPC CIDR block */
        const val DEFAULT_CIDR = "10.0.0.0/16"

        /**
         * Tag key that marks a resource as easy-db-lab's.  Every resource easy-db-lab creates
         * carries it, alongside [LEGACY_TAG_KEY].  Nothing reads it yet: infrastructure created
         * before it existed carries only the legacy key.
         */
        const val TAG_KEY = "easy_db_lab"

        /**
         * The marker tag key from the project's old name.  Still written on every resource, and
         * the only key read: IAM conditions, YACE discovery, the `down --all` VPC search, the
         * ownership checks and the data-bucket search all look for it, because older
         * infrastructure carries no other.
         */
        const val LEGACY_TAG_KEY = "easy_cass_lab"

        /** Tag value of both marker keys */
        const val TAG_VALUE = "1"

        /** The marker tags written on every resource easy-db-lab creates: the new key and the legacy key. */
        val MARKER_TAGS: Map<String, String> = mapOf(LEGACY_TAG_KEY to TAG_VALUE, TAG_KEY to TAG_VALUE)

        /** Tag key naming the cluster that created a resource, set on every VPC and resource `up` creates */
        const val CLUSTER_ID_TAG_KEY = "ClusterId"

        /** The EC2 `Name` tag key, which the console shows as the resource name and the find-or-create lookups match on */
        const val NAME_TAG_KEY = "Name"

        /** VPC name for packer infrastructure */
        const val PACKER_VPC_NAME = "easy-db-lab-packer"

        /** VPC tag key for the S3 bucket name */
        const val BUCKET_TAG_KEY = "bucket"

        /**
         * Attempts at creating a VPC on an auto-selected CIDR; each retry picks a new random
         * unused block, excluding the ones that already failed.
         */
        const val CIDR_AUTO_SELECT_MAX_ATTEMPTS = 3

        /** SOCKS5 proxy state file name */
        const val SOCKS5_PROXY_STATE_FILE = ".socks5-proxy-state"

        /**
         * The most availability zones a cluster can span.  The VPC is split into this many equal
         * subnets (VPC prefix + 3), one per zone; see `network/CidrBlock`.
         */
        const val MAX_AVAILABILITY_ZONES = 8
    }
}
