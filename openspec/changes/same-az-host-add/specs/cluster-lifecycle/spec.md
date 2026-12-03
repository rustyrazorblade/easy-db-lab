## ADDED Requirements

### Requirement: Host Add and Replacement

`up` SHALL add hosts to a running cluster when the instance count in the cluster state is higher than the number of running hosts.  A new host SHALL take the lowest alias number that no running host of its type has.  It SHALL go in the subnet of that number, round robin over the cluster's zones, so that a host that replaces a lost one lands in the lost host's zone.

`up --az <zone>` SHALL put every host the run creates in that zone.  The zone is a letter (`b`) or a full name (`us-west-2b`).  If the cluster has no subnet in that zone, `up` SHALL fail before it launches any instance.

Before any agent joins, `up` SHALL delete the K3s node of each db and app host it sets up whose node has an internal IP other than the host's, with that node's K3s node-password secret, and SHALL wait until the node is gone.  It SHALL NOT delete a node whose internal IP is the host's.

#### Scenario: Replacement takes the lost host's alias and zone
- **GIVEN** a cluster in zones a, b and c whose db hosts were `db0`, `db1` and `db2`, and `db1` was terminated
- **WHEN** the user runs `up --hosts db1`
- **THEN** `up` creates one host named `db1` in zone b
- **AND** deletes the old K3s node `db1` before the new host joins as `db1`

#### Scenario: Host in a chosen zone
- **WHEN** the user runs `up --az c` and `up` creates hosts
- **THEN** every host it creates is in zone c

#### Scenario: Unknown zone
- **WHEN** the user runs `up --az d` on a cluster with zones a, b and c
- **THEN** `up` fails with the zone in its message, and no instance is launched

#### Scenario: A live node is kept
- **WHEN** `up` sets up a host whose K3s node has the host's own IP
- **THEN** the node is not deleted
