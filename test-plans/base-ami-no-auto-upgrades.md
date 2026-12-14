# Base AMI: no automatic package upgrades or restarts

## Cluster Name

fix1338-qa

## Datacenters

single

## Steps

1. Provision, 1 control + 2 db, the freshly baked AMI, tag `embark_offhours=off`
2. Timers are masked and nothing is scheduled, on every node
3. Start Cassandra, record the restart counters
4. Force a needrestart run, check it restarts nothing
5. Tear down

Validates issues #1338 (turn off unattended-upgrades; needrestart restarted Cassandra) and #1335
(the same timer restarted chrony), fixed in the base AMI.

## Step 1 - Provision

```bash
$EDB init fix1338-qa -c 2 --ami <new cassandra ami> --tag embark_offhours=off --up
```

**Expect:** 1 control + 2 db nodes up.

## Step 2 - Timers masked

On every node (control, db0, db1):

```bash
ssh -F "$(dirname "$EDB")/sshConfig" <host> 'systemctl is-enabled apt-daily.timer apt-daily-upgrade.timer; systemctl list-timers --all | grep -i apt || echo "no apt timer listed"'
```

**Expect:** both lines print `masked`, and `no apt timer listed`.

## Step 3 - Start Cassandra

```bash
$EDB cassandra use <version>
$EDB cassandra start
```

On each db node record `systemctl show cassandra -p NRestarts -p ExecMainStartTimestamp` and
`systemctl show chrony -p ExecMainStartTimestamp`.

## Step 4 - Force needrestart

On each db node:

```bash
sudo apt-get install --reinstall -y libc6
```

**Expect:** the needrestart output lists services and restarts none. Then re-read the values from
step 3: `NRestarts`, the Cassandra start timestamp and the chrony start timestamp are unchanged.

## Step 5 - Tear down

```bash
$EDB down --auto-approve
```
