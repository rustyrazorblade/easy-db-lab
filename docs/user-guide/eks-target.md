# AWS EKS (preview)

The AWS EKS destination runs a cluster's database nodes on an EKS cluster that easy-db-lab makes
and removes. It is a preview: `profile setup`, `init`, `up`, `status` and `down` work; kits, the
observability stack and the database commands do not run on it yet.

## Set up a profile

```bash
EASY_DB_LAB_PREVIEW_DESTINATIONS=aws-eks easy-db-lab profile setup --name eks
```

Setup asks your email, the region and the credentials, and creates the profile's account bucket.
The credentials need the `EasyDBLabEC2`, `EasyDBLabIAM` and `EasyDBLabEKS` policies; the policy
offer prints them. When an EKS call is refused, the error names `EasyDBLabEKS`.
`EasyDBLabEKS` lets `down` remove the node role from any instance profile named `eks-*`: EKS names
the node group's profile `eks-<uuid>`, with no cluster or node group name in it, so a narrower
match is not possible.

## Make a cluster

Run every command from the cluster's own workspace directory, with the profile active:

```bash
export EASY_DB_LAB_PROFILE=eks
easy-db-lab init mycluster --db 3 --tag team=lab
easy-db-lab up
```

`init` checks the request before it calls AWS:

- The name must start with a letter or digit and use only letters, digits, `_` and `-`. The EKS
  cluster is named `edl-eks-<name>-<id8>`, where `id8` is the start of the cluster id, and the node
  group `edl-eks-<name>-<id8>-db`, which may be at most 100 characters, so the name may be at most
  80. A longer name is refused, never shortened.
- `--azs` defaults to `a,b,c`. EKS needs at least two zones.
- The cluster API is open to every address by default, and `--open` keeps it so. `--no-open` narrows
  it to this machine's address as AWS sees it. On a VPN or another path where the cluster API sees
  a different address, a narrowed `up` times out writing the kubeconfig and names the allowed
  addresses; run `init --clean` without `--no-open`, then `up` again.
- The VM-only options are refused: `--app` above 0, `--app.instance-type` (`--stress-instance`),
  `--vpc`, `--ami`, `--cidr`, `--cni`, the `--ebs.*` options, the Spark and OpenSearch options, and
  `--no-tailscale`.
- This destination has no observability stack yet, so `--tenant` and the `--redirect-*` options
  are refused too.

`up` makes two IAM roles, a launch template, a VPC, the EKS cluster and a node group of `--db`
nodes, then writes the workspace `kubeconfig` and waits until every node is `Ready`. It takes about
15 to 20 minutes. The kubeconfig holds a ServiceAccount token, so `kubectl`, `helm` and `k9s` work
with no AWS CLI and keep working after an SSO session expires. The token does not expire and is
bound to `cluster-admin`: the file (mode 0600) is a full admin credential for the cluster until
`down` deletes the cluster. Do not commit or share the workspace `kubeconfig`: it holds a
cluster-admin bearer token. The cluster is reached directly; no SOCKS tunnel is used.

Every resource, including the nodes' instances and volumes, carries your `--tag` values, the
easy-db-lab marker tags, the cluster id and `Owner=<your email>`.

`up` records each resource in `state.json` before it creates it. If `up` stops or fails, run it
again to resume, or run `down` to remove what it made.

## Check it

```bash
easy-db-lab status
bin/kubectl get nodes
```

`status` prints the cluster, the node group and the VPC as AWS reports them, then each node's name,
readiness, instance type and zone, and how many nodes are `Ready` out of the count `init` recorded.

## Remove it

```bash
easy-db-lab down
```

`down` waits for a cluster or node group that is still being made, then deletes the node group, the
cluster, the launch template, both roles and the VPC, each once what it depends on is gone. If a
resource cannot be deleted, `down` keeps its record and the kubeconfig, lists what is left, and
fails; run it again. `down` refuses `--all`, `--packer` and a VPC id on this destination.

```admonish warning
An EKS workspace has no backup bucket, so its state is not backed up and cannot be restored yet.
```
