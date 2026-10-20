# Packer Testing

This directory contains packer configurations and testing tools for building easy-db-lab AMIs.

## Quick Start - Test Scripts Locally

### Using Gradle (Recommended)

```shell
# Test base provisioning scripts
./gradlew testPackerBase

# Test Cassandra provisioning scripts
./gradlew testPackerCassandra

# Run all packer tests
./gradlew testPacker

# Test a specific script
./gradlew testPackerScript -Pscript=cassandra/install/install_cassandra_easy_stress.sh
```

## Shell Unit Tests (no Docker)

Scripts whose value is in their *decisions* rather than their side effects have unit tests that
stub `sudo`/`curl`/`git`/`dpkg` and assert on what would have run. They need no Docker and no
network:

```shell
# Run them all
./gradlew testCassandraScripts

# Or individually
./gradlew testCassandraInstallScript   # bin/install-cassandra-version
./gradlew testCassandraInstallLoop     # the bake-time version loop in install_cassandra.sh
./gradlew testCassandraUseScript       # bin/use-cassandra

# The base AMI JDK install (base/install/install_jdks.sh); not part of testCassandraScripts
./gradlew testBaseJdkInstall

# The base AMI chrony poll (base/install/configure_chrony_poll.sh)
./gradlew testBaseChronyPoll
```

Each test lives next to its script as `<script>.test.sh` and also runs in CI
(`.github/workflows/packer-test.yml`). This is the tier to extend when changing argument handling,
already-installed short-circuits, or JDK selection — the Docker tiers above are for scripts that
must actually install something.

## Scripts Invoked At Runtime, Not Just At Bake Time

`cassandra/bin/` holds scripts the AMI build puts on the node's `PATH` and which the CLI then
invokes over SSH against a *running* cluster:

- `install-cassandra-version` — one install code path shared by the bake-time loop and
  `easy-db-lab cassandra install <version>`
- `use-cassandra` — selects the active version, called by `easy-db-lab cassandra use`

Their flags and output are a contract with Kotlin callers in
`src/main/kotlin/com/rustyrazorblade/easydblab/commands/cassandra/`. Changing them without updating
the caller breaks a CLI command, not just a build.

### Using test-script.sh Directly

```shell
cd packer

# Test a single script
./test-script.sh cassandra/install/install_cassandra_easy_stress.sh

# Test another script
./test-script.sh base/install/install_python.sh

# Drop into interactive shell for debugging
./test-script.sh --shell
```

## Using Docker Compose

For interactive testing:

```shell
# Start interactive test environment
docker compose run --rm test

# Inside the container, scripts are mounted at /packer
bash /packer/cassandra/install/install_cassandra_easy_stress.sh
```

Run full provisioning sequences:

```shell
# Test all base provisioning scripts
docker compose up test-base

# Test all cassandra provisioning scripts
docker compose up test-cassandra
```

## Building the Test Image

The test image is built automatically when you run `test-script.sh` or docker-compose commands.

To manually rebuild:

```shell
docker build -t easy-db-lab-packer-test .
```

## Base AMI networking (Cilium ENI mode)

Cilium ENI native-routing requires the OS to leave Cilium's runtime-attached secondary ENIs
alone. `base/install/configure_cilium_eni_networkd.sh` bakes these into the image:
the boot helper `/usr/local/sbin/easydblab-primary-nic` and its unit, which run after cloud-init's
local stage and before systemd-networkd and write `/run/systemd/network/05-easydblab-primary.network`.
That file keeps the primary interface OS-managed via DHCP, matched by MAC (the interface with
`device-number` 0 in cloud-init's EC2 metadata), because its name differs by instance type: most
types name it `ens5`, but i7ie.2xlarge names it `enp39s0`.
`06-cilium-eni-unmanaged.network` matches `Driver=ena`, so every other ENA interface, under its
pre-rename `eth0` name or its final `ens6`, is `Unmanaged=yes` and Cilium owns it; and
`/etc/cloud/cloud.cfg.d/90-easydblab-no-network-hotplug.cfg` removes `hotplug` from cloud-init's
`updates.network.when`, so an ENI attach no longer re-renders `/etc/netplan/50-cloud-init.yaml`
(which would list every pod IP as a static address on `ens5` and DHCP the new ENI). Without these
the OS DHCPs the new ENI and adds a competing default route, multi-homing the host and breaking
IMDS/egress/kubelet. The files are inert on Flannel (no secondary ENIs are ever attached) and are
covered by `./gradlew testPackerBase` and `./gradlew testBaseCiliumEniNetworkd`.

## Base AMI clock sync

Ubuntu's EC2 image polls the Amazon Time Sync Service every 16 s (`minpoll 4 maxpoll 4` in `/etc/chrony/conf.d/00-cpc.conf`). Between polls the kernel's clock error bound (`maxerror`) grows at 500 ppm, so it reaches about 8 ms before each update.  That is too much for databases that use the bound for correctness.

`base/install/configure_chrony_poll.sh` sets `minpoll 3 maxpoll 3` (8 s) on every Time Sync source line (`169.254.169.123` and `fd00:ec2::123`) and keeps the other options on the line.  The bake fails if the image has no Time Sync source.  The script is covered by `./gradlew testBaseChronyPoll`.

## Documentation

See [TESTING.md](TESTING.md) for comprehensive testing documentation including:
- Usage examples
- Troubleshooting
- CI integration
- Best practices

## Directory Structure

```
packer/
├── base/                    # Base AMI configuration
│   ├── base.pkr.hcl        # Packer config for base image
│   └── install/            # Base installation scripts
├── cassandra/              # Cassandra AMI configuration
│   ├── cassandra.pkr.hcl  # Packer config for Cassandra image
│   ├── bin/                # Scripts placed on the node's PATH, also called at runtime
│   └── install/            # Cassandra installation scripts
├── Dockerfile              # Test environment (mimics Ubuntu 24.04 AMI)
├── docker-compose.yml      # Test orchestration
├── test-script.sh          # Script testing utility
└── TESTING.md              # Comprehensive testing guide
```
