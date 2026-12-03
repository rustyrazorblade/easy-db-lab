## 1. Zone label and stable ordinals

- [x] 1.1 `K3sClusterService.getNodeLabels` adds `topology.kubernetes.io/zone` from the host's recorded zone (tests in `K3sClusterServiceTest`).
- [x] 1.2 `up` labels each node with the ordinal of its alias and its zone (`UpTest`).

## 2. PVs by ordinal

- [x] 2.1 `PersistentVolumeConfig` takes the ordinals to create; `platform create-pvs` and the `platform-pvs` step pass each host's alias ordinal (`PlatformCreatePvsTest`, `WorkloadStepExecutorTest`).
- [x] 2.2 `platform create-pvs --hosts` creates only the named hosts' PVs and directories, and fails on an unknown alias.

## 3. Host add in a chosen zone

- [x] 3.1 New hosts take the lowest free alias numbers (`InstanceSpecFactoryTest`).
- [x] 3.2 `EC2InstanceService.createInstances` names and places each host by its ordinal, or in the `--az` subnet (`EC2InstanceServiceTest`).
- [x] 3.3 `up --az` resolves a letter or a full zone name to the cluster's subnet, and fails before launch on an unknown zone (`UpTest`).

## 4. Reused node names

- [x] 4.1 `K8sService.removeStaleNode` deletes a node whose internal IP is not the host's, with its node-password secret, and waits until it is gone (K3s integration test).
- [x] 4.2 `up` runs it for each worker host it sets up, after the server is up and before agents join (`UpTest`).

## 5. Docs

- [x] 5.1 `docs/user-guide/platform-substrate.md`: zone label, ordinals, `--hosts`, and the replacement steps.
- [x] 5.2 `docs/reference/commands.md`: `up --hosts` and `--az`.
