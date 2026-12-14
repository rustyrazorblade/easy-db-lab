# Lab Plan: Primary ENI boot network on the new base AMI (issue 1336)

## Objective

Prove that nodes booted from the newly baked AMI get network from `edl-primary-eni-network.service`, with Cilium and with Flannel (one run each), and that `down` still flushes and tears down.  Any manual intervention is a FAIL.

## Cluster Name

eni-boot (run once with `CNI=cilium`, then once with `CNI=flannel`; each run has its own workspace and is torn down before the next)

## Datacenters

single

## Environment

Single DC, `us-west-2`, amd64.  1 control node plus 2 db nodes on `i4i.xlarge`, 0 app nodes, AZs `a` and `b`.  `--ami` is the AMI the bake of this branch produced.  Tag `embark_offhours=off`.  Profile `easy-db-lab`.

## Steps

### 1. Provision (set `CNI` to `cilium` or `flannel`)

```bash
$EDB init eni-boot --cni $CNI --db.count 2 --db.instance-type i4i.xlarge --azs ab --ami $AMI --tag embark_offhours=off --up
```

Pass: `up` completes with no error and no node is reported failed.

### 2. The unit ran on every node and wrote the 05 file

```bash
CLUSTER_DIR=$(dirname "$EDB")
for n in control0 db0 db1; do "$CLUSTER_DIR/bin/ssh" $n 'systemctl show -p Result,ExecMainStatus edl-primary-eni-network.service; cat /run/systemd/network/05-cilium-eni-primary.network; networkctl status $(ip -o route show default | awk "{print \$5; exit}") --no-pager | grep "Network File"'; done
```

Pass on every node: `Result=success`, `ExecMainStatus=0`, a `PermanentMACAddress=` line and `DHCP=ipv4` in the 05 file, and `Network File:` naming the `/run` 05 file.

### 3. EC2 status checks

```bash
for id in $(jq -r '.hosts[][].instanceId' "$CLUSTER_DIR/state.json"); do aws ec2 describe-instance-status --instance-ids $id --include-all-instances --profile easy-db-lab --region us-west-2 --query 'InstanceStatuses[0].[InstanceStatus.Status,SystemStatus.Status]' --output text; done
```

Pass: every instance reports `ok ok`.

### 4. Down flushes and tears down

```bash
$EDB down --auto-approve
```

Pass: the tail save completes, the teardown completes, and exit code is 0.

## Not tested

Other instance families and arm64 images, and a `down` after a failed `up`.
