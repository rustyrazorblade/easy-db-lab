# Base AMI: no automatic package upgrades or restarts

## Cluster Name

no-auto-upgrades-qa

## Datacenters

single

## Steps

1. Provision, 1 control + 2 db, the freshly baked AMI, tag `embark_offhours=off`
2. Timers masked, config in place, nothing scheduled, on every node
3. Start Cassandra, record the restart counters
4. Force a needrestart run, check it restarts nothing
5. Tear down

Validates issues #1338 (turn off unattended-upgrades; needrestart restarted Cassandra) and #1335
(the same timer restarted chrony), fixed in the base and cassandra AMIs.

## Step 1 - Provision

```bash
$EDB init no-auto-upgrades-qa -c 2 --ami <new cassandra ami> --tag embark_offhours=off --up
```

**Expect:** 1 control + 2 db nodes up.

## Step 2 - Masked and configured

On every node (control0, db0, db1):

```bash
ssh -F "$(dirname "$EDB")/sshConfig" <host> 'systemctl is-enabled apt-daily.timer apt-daily-upgrade.timer unattended-upgrades.service; systemctl list-timers --all --no-pager | grep -i apt || echo "no apt timer listed"; cat /etc/apt/apt.conf.d/20auto-upgrades /etc/needrestart/conf.d/50-edl-list-only.conf; command -v snap && snap refresh --time'
```

**Expect:** three `masked` lines; the apt timers with no next or last run; both `APT::Periodic`
values `"0"`; `$nrconf{restart} = 'l';`; when snap exists, a `hold:` line.

## Step 3 - Start Cassandra

```bash
$EDB cassandra use <version>
$EDB cassandra start
```

On each db node record `systemctl show cassandra -p NRestarts -p ExecMainStartTimestamp`, and on
every node (control0 too) `systemctl show chrony -p ExecMainStartTimestamp`.

## Step 4 - Force needrestart

On each db node (the image has no apt lists, so update first):

```bash
sudo apt-get update
sudo apt-get install --reinstall -y libc6
```

**Expect:** the install exits 0 and prints the needrestart list ("Service restarts being
deferred"), restarting nothing. Then re-read step 3's values: `NRestarts`, the Cassandra start
timestamp and the chrony start timestamp are unchanged, on every node that was recorded.

## Step 5 - Tear down

```bash
$EDB down --auto-approve
```
