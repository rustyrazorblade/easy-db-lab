# Packer: AMI builds and provisioning scripts

## Building AMIs

**`build-image` / `build-base` / `build-cassandra` bake from `build/install/easy-db-lab/packer/`, not from the working tree.** `Context.appHome` points at the Gradle `installDist` output, so a change under `packer/` does not reach an AMI until `./gradlew installDist` has run — committing it is not enough, and nothing in the build output says which copy it used. Always run `./gradlew installDist` before baking, exactly as you would after changing Kotlin source.

The images are stacked: `cassandra = base + the db-node setup` (no Cassandra version is baked; the CLI installs versions on demand), and `cassandra.pkr.hcl` selects the most recent `available` base AMI, so a base AMI that a parallel bake is still registering is skipped. A change under `packer/base/` therefore needs **both** images rebuilt (`build-image`), not just the Cassandra one.

Under the `ssm` SSH transport, Packer reaches the builder with `ssh_interface = "session_manager"` and runs in a derived image (`services/packer/PackerImage.kt`), built locally from the packaged `containers/packer-ssm.Dockerfile` resource and tagged by its content hash. Editing that Dockerfile is enough to get a rebuild on the next `ssm` AMI build. The Dockerfile pins the Packer base image by digest and the Session Manager plugin by version and per-architecture SHA-256; upgrading either means changing the pin and its checksum together.

Both templates take `ssh_keep_alive_interval` and `ssh_read_write_timeout`, and `Packer.buildCommand` passes them for every transport (`AwsConstants.Packer.SSH_KEEP_ALIVE_INTERVAL` / `SSH_READ_WRITE_TIMEOUT`, 10s and 2m). The timeout is the only thing that bounds a stream that went silent: the SDK's keepalive alone never fails a command. Every attempt runs with `PACKER_LOG_PATH` set to a fresh owner-only directory under `<profile>/packer-logs/` (`services/packer/PackerLogs.kt`; the log holds the SSM session token, never publish it). `PackerFailure.fromLog` classifies a failure by the last `Build '...' errored` line, and `PackerBuildAttempts` (a resilience4j retry on the result) reruns a `SessionDropped` build from a new builder, up to `MAX_BUILD_ATTEMPTS`. Each build has a build id (`Packer.newBuildId`), passed in `marker_tags` as `easy_db_lab_build_id`, and runs on a `BuildSite` (`containers/BuildSite.kt`) opened in its own region by `services/aws/AwsBuildSites`: it ensures the packer VPC there, imports the profile key as `easy-db-lab-build-<id>` when the region is not the profile's (deleted on close), and binds `providers/aws/Ec2BuilderInstances`, which lists only live instances with the build id and `easy_cass_lab=1` in an easy-db-lab packer VPC. The last attempt's diagnostics are read over `providers/ssh/RegionalRemoteOperations` for the build region, since an `ssm` session reaches only its own region. That build's instances are terminated between attempts (`services/packer/BuilderCleaner.kt` returns a `BuilderCleanup`; `PackerBuildAttempts` decides the `CleanupPlan`: only the last failed attempt is inspected, and kept under `--keep-on-error`); `services/packer/PackerAttempt.kt` classifies an attempt and builds its event. A cleanup that could not list or terminate them, or that threw, is `BuilderCleanup.Unresolved` and stops the retry, so a second builder never runs beside one that may still be up. Do not use the shell provisioner's `max_retries` instead: the scripts are not idempotent.

## Packer Script Testing

Test packer provisioning scripts locally using Docker (no AWS required):

```bash
# Test base provisioning scripts
./gradlew testPackerBase

# Test Cassandra provisioning scripts
./gradlew testPackerCassandra

# Run all packer tests
./gradlew testPacker

# Test a specific script
./gradlew testPackerScript -Pscript=cassandra/install/install_cassandra_easy_stress.sh
```

Shell scripts whose logic (argument handling, already-installed short-circuits, JDK selection)
matters more than their side effects also have plain shell unit tests that stub `sudo`/`curl`/`git`
and need no Docker:

```bash
./gradlew testCassandraScripts
./gradlew testBaseJdkInstall   # base AMI JDK install (install_jdks.sh)
./gradlew testBaseChronyPoll   # base AMI chrony poll (configure_chrony_poll.sh)
./gradlew testBasePrimaryEniNetwork   # base AMI primary ENI boot script (edl-primary-eni-network)
./gradlew testBaseNoAutoUpgrades   # base AMI post-reboot check that auto-upgrades are off (verify_no_auto_upgrades.sh)
```

`base/install/edl-primary-eni-network` is a **boot-time** script, not a bake step: `configure_cilium_eni_networkd.sh` installs it to `/usr/local/sbin/` and enables `edl-primary-eni-network.service`, which runs it on every boot before `systemd-networkd`. It writes the primary ENI's `05-cilium-eni-primary.network` to **`/run/systemd/network/`**, matched by the IMDS primary MAC, never to `/etc` — a file in `/etc` would be baked into the cassandra AMI with the bake instance's MAC. It reads `/run/cloud-init/instance-data-sensitive.json` (root-only, full `ds` tree), not `instance-data.json`, where cloud-init 26.2 redacts the whole `ds` key. The bake reboots the builder and runs `base/install/verify_primary_eni_boot.sh` near the end, so the boot path is proven with the installed cloud-init; the bake-time run in `configure_cilium_eni_networkd.sh` reads data the source image's cloud-init wrote and cannot see an upgrade's change. It stays POSIX sh.

**The base AMI turns off automatic package upgrades and restarts.** A lab host must not upgrade or restart packages during a test, and every host of a cluster keeps the same package versions. `install/disable_unattended_upgrades.sh` masks `apt-daily.timer`, `apt-daily-upgrade.timer` and `unattended-upgrades.service`, writes `/etc/apt/apt.conf.d/20auto-upgrades` with both `APT::Periodic` values `"0"` (plus the debconf answer `false`), writes a needrestart drop-in (`$nrconf{restart} = 'l';`, list only) in `/etc/needrestart/conf.d/`, and holds snap auto-refresh (amazon-ssm-agent is a snap). Left on, the daily timer upgraded libc6 and restarted Cassandra (no drain) and chrony on every host in the middle of a test. Package upgrades happen only at bake time (`prepare_instance.sh` of each image), never on a running host. The step runs after every install step so a later package step cannot turn the timers on. `install/verify_no_auto_upgrades.sh` re-checks the result: after the reboot in the base bake, and as the last step before the cleanup in the cassandra bake, which upgrades and installs packages again. The cassandra template cannot read the base tree (Packer mounts only the template's own directory), so the base image installs the script as `/usr/local/sbin/edl-verify-no-auto-upgrades`. The installed copy is whichever version the base AMI shipped, so a change to the verify script reaches the cassandra bake only after the base is rebaked. Tests: `verify_no_auto_upgrades.test.sh` and the round trip `disable_unattended_upgrades.test.sh` (`testBaseNoAutoUpgrades`). The user-facing text is the "Package upgrades" section of [`docs/user-guide/node-tuning.md`](../docs/user-guide/node-tuning.md).

CI's "Test Changed Scripts" job (`.github/workflows/packer-test.yml`) runs a changed `*.test.sh` with `bash`, runs a changed script that has a sibling `<name>.test.sh` through that test (it needs a booted host the test container is not), and runs every other changed script in the test container.

Its test, `edl-primary-eni-network.test.sh`, needs no Docker: the script reads its input file and both network dirs from `EDL_INSTANCE_DATA` (or the directory `EDL_CLOUD_INIT_RUN_DIR`, which holds `instance-data-sensitive.json`), `EDL_RUN_NETWORK_DIR` and `EDL_ETC_NETWORK_DIR`. Packer uploads it to `/tmp` with a `file` provisioner; `test-base` in `docker-compose.yml` points `EDL_PRIMARY_ENI_SCRIPT_SOURCE` at the mounted copy instead.

Scripts in `packer/cassandra/bin/` are **not bake-time-only** — the AMI puts them on the node's
`PATH` and the CLI invokes them over SSH against a running cluster (`cassandra install`,
`cassandra use`). Their flags and output are a contract with Kotlin callers; see
[`commands/CLAUDE.md`](../src/main/kotlin/com/rustyrazorblade/easydblab/commands/CLAUDE.md).

`packer/cassandra/lib/edl-cassandra-agents.sh` (installed to `/usr/local/lib/`) picks the AxonOps
agent from the release's own jar name. Metrics come from the OpenTelemetry Java agent, which is one
jar for every release and needs no such selection. The library is sourced by `cassandra.in.sh`, which
Cassandra's `bin/cassandra` runs under **`/bin/sh` (dash), not bash** — so it must stay POSIX sh.
A bashism there does not degrade to "no metrics"; dash fails to parse the file and Cassandra will
not start. `edl-cassandra-agents.test.sh` exercises the functions through a real `/bin/sh` for
exactly this reason.

For more details, see [packer/README.md](README.md) and [packer/TESTING.md](TESTING.md).
