## MODIFIED Requirements

### Requirement: Node Labels

The system SHALL label all cluster nodes at `up` time:

| Label | Values | Applied to |
|---|---|---|
| `type` | `db`, `app`, `control` | All nodes |
| `easydblab.com/node-ordinal` | `0`, `1`, `2`, … | `db` and `app` nodes |
| `topology.kubernetes.io/zone` | the EC2 availability zone, e.g. `us-west-2b` | `db` and `app` nodes |

The ordinal SHALL be the number in the node's alias (`db2` has ordinal 2), not the node's position in the host list, so that a lost or added host does not change another node's ordinal.  The zone SHALL be the instance's EC2 placement zone.

Kits use `nodeSelector: type: db` (or `app`) to constrain placement, and PVs use `easydblab.com/node-ordinal` for pre-binding.

#### Scenario: Nodes labeled at up time
- **WHEN** a cluster is brought up
- **THEN** all nodes carry a `type` label of `db`, `app`, or `control`
- **AND** `db` and `app` nodes carry an `easydblab.com/node-ordinal` label starting at `0`
- **AND** `db` and `app` nodes carry a `topology.kubernetes.io/zone` label with their zone

#### Scenario: Ordinal follows the alias
- **GIVEN** a cluster whose db hosts are `db0` and `db2`, because `db1` was lost
- **WHEN** `up` labels the nodes
- **THEN** `db2` carries ordinal `2`, not `1`

### Requirement: Persistent Volumes

Per-kit PVs SHALL be created lazily at install time, not at cluster-up time. One PV per db node is created by `platform create-pvs`:

- **Path**: `/mnt/db1/<kit>` on each host
- **StorageClass**: `local-storage-wfc`
- **Affinity**: `easydblab.com/node-ordinal=N` matches ordinal N
- **ClaimRef**: pre-bound to `<volumeClaimTemplateName>-<kit>-N` so StatefulSets bind deterministically

N SHALL be the ordinal of the node the PV is for.  A `platform-pvs` step with a fixed `count` SHALL create the PVs `0` until `count`.

#### Scenario: PVs created lazily at install time
- **WHEN** `platform create-pvs` runs for a kit
- **THEN** one PV per db node is created at `/mnt/db1/<kit>` with StorageClass `local-storage-wfc`
- **AND** each PV has affinity `easydblab.com/node-ordinal=N` and a claimRef pre-bound to `<volumeClaimTemplateName>-<kit>-N`

#### Scenario: PVs follow the node ordinals
- **GIVEN** db hosts `db0`, `db2` and `db3`
- **WHEN** `platform create-pvs` runs for a kit
- **THEN** it creates the PVs with ordinals 0, 2 and 3

### Requirement: `platform` Commands

The `platform` command group SHALL provide `create-pvs` and `info` subcommands.

#### `platform create-pvs`

```
platform create-pvs --kit <name> --size <Gi> [--node-type db|app] [--hosts <aliases>]
```

Creates one PV per node of the specified type, and the `/mnt/db1/<kit>` directory on each node. Safe to re-run: if the PV exists with a stale claimRef UID (the PVC was deleted), the UID is cleared and the PV is returned to `Available`.

With `--hosts`, a comma-separated list of aliases, it SHALL create the PVs and directories of only those hosts, and SHALL NOT touch the other nodes.  It SHALL fail, creating nothing, when an alias is not a host of the node type.

#### `platform info`

Displays StorageClasses, available PV counts per node pool, node selector labels, and ordinal key. Used to verify substrate readiness before deploying a kit.

#### Scenario: create-pvs is safe to re-run
- **WHEN** `platform create-pvs` runs against a PV that exists with a stale claimRef UID because the PVC was deleted
- **THEN** the UID is cleared and the PV is returned to `Available`

#### Scenario: create-pvs for one added host
- **GIVEN** db hosts `db0`, `db1` and `db2`
- **WHEN** the user runs `platform create-pvs --kit k --size 1Ti --hosts db2`
- **THEN** only the PV with ordinal 2 is created, and only `db2` gets the directory `/mnt/db1/k`

#### Scenario: create-pvs rejects an unknown host
- **WHEN** `--hosts` names an alias that is not a host of the node type
- **THEN** the command fails with the alias in its message and creates no PV

#### Scenario: platform info reports substrate readiness
- **WHEN** the user runs `platform info`
- **THEN** the output displays StorageClasses, available PV counts per node pool, node selector labels, and the ordinal key
