## Why

A database test needs to replace a lost node with a new host in the lost node's zone, and to remove a node for good.  Three things block that today:

- K3s nodes carry no zone label, so a test cannot check where a node is.
- `up` names a new host from the count of running hosts.  With `db1` lost and `db0`, `db2` running, it creates a second `db2`.  It also picks the host's zone from that index, so a replacement can land in the wrong zone.
- `up` sets `easydblab.com/node-ordinal` by list position, and `platform create-pvs` makes PVs `0` until the host count.  When a host is lost, ordinals and PVs move to other hosts.

## What Changes

- `db` and `app` nodes get the label `topology.kubernetes.io/zone`, the instance's EC2 zone.  The K3s agent config sets it when the node joins, and `up` sets it again with the ordinal.
- The node ordinal is the number in the alias (`db2` is 2), in `up`'s labels and in the PVs of `platform create-pvs` and the kit `platform-pvs` step.
- `up` gives a new host the lowest alias number that no running host has.  The host goes in the subnet of that number, as at first launch, so a replacement lands in the lost host's zone.
- `up --az <zone>` puts every host the run creates in that zone.  It takes `b` or `us-west-2b`, and fails before any launch if the cluster has no subnet there.
- Before agents join, `up` deletes the K3s node (and its node-password secret) of each host it sets up whose node has another host's IP, and waits until it is gone.  K3s refuses a reused name otherwise.
- `platform create-pvs --hosts <aliases>` creates the PVs and data directories of only those hosts.

## Scope

**In:** the items above, with unit tests, a K3s integration test for stale-node removal, and the user docs.

**Out:**
- A command that terminates an instance; the test terminates it with the AWS CLI or console.
- Moving a PV to a new host.  A PV selects an ordinal, so it follows the alias.
- Zone-aware scheduling for any kit.

## Capabilities

- `platform-substrate`: MODIFIED node labels and persistent volumes; MODIFIED `platform create-pvs`.
- `cluster-lifecycle`: ADDED host add and replacement.
