# Platform Substrate Spec

## Purpose

The platform substrate is the set of K8s primitives that easy-db-lab provisions on every cluster, allowing any kit to be deployed without a bespoke Kotlin manifest builder.

## Requirements

### Requirement: StorageClasses

The system SHALL provision two StorageClasses at `up` time:

| Name | Binding Mode | Reclaim Policy | Use |
|---|---|---|---|
| `local-storage` | `Immediate` | `Retain` | Legacy / direct-bound PVs |
| `local-storage-wfc` | `WaitForFirstConsumer` | `Delete` | Per-kit PVs via `install` / `platform create-pvs` |

`local-storage-wfc` is required for StatefulSet kits because Kubernetes must know which node the pod schedules on before binding the PV.

#### Scenario: StorageClasses provisioned at up time
- **WHEN** a cluster is brought up
- **THEN** the `local-storage` and `local-storage-wfc` StorageClasses are provisioned
- **AND** `local-storage-wfc` uses `WaitForFirstConsumer` binding so StatefulSet kits bind PVs only after the pod's node is known

### Requirement: Node Labels

The system SHALL label all cluster nodes at `up` time:

| Label | Values | Applied to |
|---|---|---|
| `type` | `db`, `app`, `control` | All nodes |
| `easydblab.com/node-ordinal` | `0`, `1`, `2`, … | `db` and `app` nodes |

Kits use `nodeSelector: type: db` (or `app`) to constrain placement, and PVs use `easydblab.com/node-ordinal` for pre-binding.

#### Scenario: Nodes labeled at up time
- **WHEN** a cluster is brought up
- **THEN** all nodes carry a `type` label of `db`, `app`, or `control`
- **AND** `db` and `app` nodes carry an `easydblab.com/node-ordinal` label starting at `0`

### Requirement: Database workloads set no resource requests or limits

A database SHALL use all of its node's hardware. No database workload a kit runs SHALL set a CPU or memory request or limit: not a pod, a StatefulSet, or an operator custom resource that creates them (for example a CNPG `Cluster`, a `ClickHouseInstallation`, a `TidbCluster` or a `KafkaNodePool`). A storage request on a claim is a claim size and is allowed.

Observability pods and other control-node pods MAY set requests and limits, because several share the control node. Each SHALL be sized from a measurement stated beside it.

#### Scenario: No built-in database kit sets a compute quota
- **WHEN** every manifest template of every built-in kit whose `kit.yaml` declares `type: db` is rendered with its defaults
- **THEN** no object in it sets a `requests` or `limits` entry other than `storage`

### Requirement: Persistent Volumes

Per-kit PVs SHALL be created lazily at install time, not at cluster-up time. One PV per db node is created by `platform create-pvs`:

- **Path**: `/mnt/db1/<kit>` on each host
- **StorageClass**: `local-storage-wfc`
- **Affinity**: `easydblab.com/node-ordinal=N` matches ordinal N
- **ClaimRef**: pre-bound to `<volumeClaimTemplateName>-<kit>-N` so StatefulSets bind deterministically

#### Scenario: PVs created lazily at install time
- **WHEN** `platform create-pvs` runs for a kit
- **THEN** one PV per db node is created at `/mnt/db1/<kit>` with StorageClass `local-storage-wfc`
- **AND** each PV has affinity `easydblab.com/node-ordinal=N` and a claimRef pre-bound to `<volumeClaimTemplateName>-<kit>-N`

### Requirement: `platform` Commands

The `platform` command group SHALL provide `create-pvs` and `info` subcommands.

#### `platform create-pvs`

```
platform create-pvs --kit <name> --size <Gi> [--node-type db|app]
```

Creates one PV per node of the specified type. Safe to re-run: if the PV exists with a stale claimRef UID (the PVC was deleted), the UID is cleared and the PV is returned to `Available`.

#### `platform info`

Displays StorageClasses, available PV counts per node pool, node selector labels, and ordinal key. Used to verify substrate readiness before deploying a kit.

#### Scenario: create-pvs is safe to re-run
- **WHEN** `platform create-pvs` runs against a PV that exists with a stale claimRef UID because the PVC was deleted
- **THEN** the UID is cleared and the PV is returned to `Available`

#### Scenario: platform info reports substrate readiness
- **WHEN** the user runs `platform info`
- **THEN** the output displays StorageClasses, available PV counts per node pool, node selector labels, and the ordinal key

### Requirement: Template Variable Contract

All install templates SHALL receive these standard variables from cluster state:

| Variable | Source |
|---|---|
| `__CLUSTER_NAME__` | `ClusterState.name` |
| `__CONTROL_HOST__` | Control node public IP (alias for `__CONTROL_HOST_PUBLIC__`) |
| `__CONTROL_HOST_PUBLIC__` | Control node public IP |
| `__CONTROL_HOST_PRIVATE__` | Control node private IP (for intra-cluster connectivity) |
| `__DB_NODE_COUNT__` | Count of `ServerType.Database` hosts |
| `__APP_NODE_COUNT__` | Count of `ServerType.Stress` hosts |
| `__BUCKET_NAME__` | `ClusterState.dataBucket` (falls back to `s3Bucket`) |
| `__REGION__` | the region of the state's `target.location` |
| `__STORAGE_CLASS_WFC__` | `Constants.K8s.LOCAL_STORAGE_WFC_CLASS` |
| `__KIT_NAME__` | Kit name (e.g. `clickhouse`) |
| `__STORAGE_SIZE__` | `--size` flag value (e.g. `100Gi`) |
| `__KUBECONFIG__` | Absolute path of the workspace kubeconfig, for typed steps and manifests; a kit script uses the `KUBECONFIG` the CLI sets for its process instead |
| `__STORE_*__` | The kit storage contract (see the `Kits reach object storage only through the STORE variables` requirement in the `typed-install-steps` spec) |

Kit-specific subcommands add extra variables (e.g. `__REPLICAS__`, `__WORKERS__`). Unresolved `__VAR__` placeholders emit a warning but do not fail the render.

#### Scenario: Standard variables substituted into templates
- **WHEN** an install template is rendered
- **THEN** the standard variables are substituted from cluster state
- **AND** an unresolved `__VAR__` placeholder emits a warning but does not fail the render

### Requirement: ECR Image Pull via Kubelet Credential Provider

Every node's kubelet SHALL pull images from the account's Amazon ECR using the node's instance
role, through the `ecr-credential-provider` kubelet image credential provider, with no per-pod
`imagePullSecrets`. The provider binary and a `CredentialProviderConfig` SHALL be baked into the
AMI for both architectures (amd64 and arm64), and the K3s server and agent SHALL be started with
`--kubelet-arg=image-credential-provider-config=<path>` and
`--kubelet-arg=image-credential-provider-bin-dir=<dir>`.

The `CredentialProviderConfig` SHALL match the ECR hostnames `*.dkr.ecr.*.amazonaws.com`,
`*.dkr.ecr.*.amazonaws.com.cn` and `*.dkr.ecr-fips.*.amazonaws.com`, use a `defaultCacheDuration`
of `12h`, and declare the provider `apiVersion` `credentialprovider.kubelet.k8s.io/v1`. The
provider SHALL resolve region and credentials from IMDSv2, so the instance metadata hop limit
MUST permit kubelet on the host to reach it (the launched instances and the AMI build both set a
hop limit of 2). No cluster workload (stress jobs, the sidecar
DaemonSet, kits, `kubectl run`) SHALL attach an ECR pull secret.

#### Scenario: A pod with an ECR image pulls with no pull secret
- **WHEN** a pod naming a `*.dkr.ecr.*.amazonaws.com` image with no `imagePullSecrets` is scheduled on a db node, an app node, or the control node, in a namespace easy-db-lab did not create
- **THEN** kubelet obtains credentials from the node instance role through `ecr-credential-provider` and the image pulls and runs

#### Scenario: Stress and sidecar images need no pull secret
- **WHEN** `cassandra stress --image <ECR image>` runs or the sidecar DaemonSet deploys a custom ECR image
- **THEN** the workload pulls the image with no `ecr-pull-secret` present
