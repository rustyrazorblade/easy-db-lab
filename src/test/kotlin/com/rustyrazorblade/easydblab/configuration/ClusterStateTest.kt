package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.configuration.aws.FlatInitConfigModule
import com.rustyrazorblade.easydblab.configuration.aws.aws
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.io.File
import java.time.Instant

class ClusterStateTest {
    /** Every source a record can carry survives a save and load, with the node's active version. */
    @ParameterizedTest
    @EnumSource(CassandraSource::class)
    fun `a node's installed records and active version round-trip`(
        source: CassandraSource,
        @TempDir tempDir: File,
    ) {
        val manager = ClusterStateManager(File(tempDir, "state.json"), FlatInitConfigModule())
        val record =
            InstalledVersion(
                version = "5.0-HEAD",
                java = "17",
                javaSupported = listOf("11", "17"),
                python = "3.11.9",
                source = source,
                url = "https://example.com/apache-cassandra-5.0-HEAD-bin.tar.gz",
                branch = "cassandra-5.0".takeIf { source == CassandraSource.GIT },
                antFlags = "-Duse.jdk11=true".takeIf { source == CassandraSource.GIT },
            )
        val other = record.copy(version = "4.1.7", java = "11", javaSupported = listOf("8", "11"))
        val state =
            ClusterState(
                name = "c",
                nodes =
                    mutableMapOf(
                        "db0" to NodeState("5.0-HEAD", "17", mutableMapOf("5.0-HEAD" to record, "4.1.7" to other)),
                    ),
            )

        manager.replace(state)
        val loaded = manager.load()

        assertThat(loaded.nodes["db0"]).isEqualTo(state.nodes["db0"])
    }

    /** A state.json written before the record existed still carries a top-level `versions` map. */
    @Test
    fun `a state with the old versions key loads, keeping the node versions`(
        @TempDir tempDir: File,
    ) {
        val stateFile = File(tempDir, "state.json")
        stateFile.writeText(
            """
            {
              "name": "old",
              "default": {"version": "5.0", "javaVersion": "17"},
              "nodes": {"db0": {"version": "4.1", "javaVersion": "11"}},
              "versions": {"db0": "4.1"}
            }
            """.trimIndent(),
        )

        val loaded = ClusterStateManager(stateFile, FlatInitConfigModule()).load()

        assertThat(loaded.nodes["db0"]).isEqualTo(NodeState("4.1", "11"))
        assertThat(loaded.default.version).isEqualTo("5.0")
    }

    @Test
    fun `ClusterState should save and load InitConfig correctly`(
        @TempDir tempDir: File,
    ) {
        // Set the file path to use temp directory
        val stateFile = File(tempDir, "state.json")
        val manager = ClusterStateManager(stateFile, FlatInitConfigModule())

        // Create InitConfig with test data
        val initConfig =
            InitConfig(
                dbInstances = 3,
                stressInstances = 1,
                instanceType = "m5d.xlarge",
                stressInstanceType = "c5.2xlarge",
                azs = listOf("a", "b", "c"),
                region = "us-west-2",
                name = "test-cluster",
                open = false,
                controlInstances = 1,
                controlInstanceType = "t3.xlarge",
                tags = mapOf("env" to "test", "team" to "platform"),
                target =
                    AwsInitConfig(
                        ami = "ami-12345",
                        ebsType = "gp3",
                        ebsSize = 256,
                        ebsIops = 3000,
                        ebsThroughput = 125,
                        ebsOptimized = true,
                    ),
            )

        // Create and save ClusterState
        val originalState =
            ClusterState(
                name = "test-cluster",
                initConfig = initConfig,
            )
        manager.replace(originalState)

        // Verify file was created
        assertThat(stateFile).exists()

        // Load the state back
        val loadedState = manager.load()

        // Verify all fields match
        assertThat(loadedState.name).isEqualTo("test-cluster")

        // Verify InitConfig was preserved
        assertThat(loadedState.initConfig).isNotNull
        val loadedConfig = loadedState.initConfig!!

        assertThat(loadedConfig.dbInstances).isEqualTo(3)
        assertThat(loadedConfig.stressInstances).isEqualTo(1)
        assertThat(loadedConfig.instanceType).isEqualTo("m5d.xlarge")
        assertThat(loadedConfig.stressInstanceType).isEqualTo("c5.2xlarge")
        assertThat(loadedConfig.azs).containsExactly("a", "b", "c")
        assertThat(loadedConfig.aws.ami).isEqualTo("ami-12345")
        assertThat(loadedConfig.region).isEqualTo("us-west-2")
        assertThat(loadedConfig.name).isEqualTo("test-cluster")
        assertThat(loadedConfig.aws.ebsType).isEqualTo("gp3")
        assertThat(loadedConfig.aws.ebsSize).isEqualTo(256)
        assertThat(loadedConfig.aws.ebsIops).isEqualTo(3000)
        assertThat(loadedConfig.aws.ebsThroughput).isEqualTo(125)
        assertThat(loadedConfig.aws.ebsOptimized).isTrue()
        assertThat(loadedConfig.open).isFalse()
        assertThat(loadedConfig.controlInstances).isEqualTo(1)
        assertThat(loadedConfig.controlInstanceType).isEqualTo("t3.xlarge")
        assertThat(loadedConfig.tags).containsEntry("env", "test")
        assertThat(loadedConfig.tags).containsEntry("team", "platform")
    }

    @Test
    fun `ClusterState should handle null InitConfig gracefully`(
        @TempDir tempDir: File,
    ) {
        // Set the file path to use temp directory
        val stateFile = File(tempDir, "state.json")
        val manager = ClusterStateManager(stateFile, FlatInitConfigModule())

        // Create ClusterState without InitConfig (backward compatibility)
        val state =
            ClusterState(
                name = "legacy-cluster",
                initConfig = null,
            )
        manager.replace(state)

        // Load it back
        val loadedState = manager.load()

        // Verify it loads correctly with null InitConfig
        assertThat(loadedState.name).isEqualTo("legacy-cluster")
        assertThat(loadedState.initConfig).isNull()
    }

    @Test
    fun `InitConfig region should be used for datacenter determination`() {
        // Create InitConfig with specific region
        val initConfig =
            InitConfig(
                target = AwsInitConfig(),
                dbInstances = 3,
                stressInstances = 0,
                instanceType = "m5d.xlarge",
                stressInstanceType = "c5.2xlarge",
                azs = listOf(),
                region = "eu-west-1",
                name = "eu-cluster",
                open = false,
                controlInstances = 1,
                controlInstanceType = "t3.xlarge",
                tags = mapOf(),
            )

        // The region should be used as the datacenter name for EC2Snitch
        assertThat(initConfig.region).isEqualTo("eu-west-1")

        // This is what will be used for CASSANDRA_DATACENTER
        val datacenter = initConfig.region
        assertThat(datacenter).isEqualTo("eu-west-1")
    }

    @Test
    fun `ClusterState should load legacy state file without InitConfig`(
        @TempDir tempDir: File,
    ) {
        // Set the file path to use temp directory
        val stateFile = File(tempDir, "state.json")
        val manager = ClusterStateManager(stateFile, FlatInitConfigModule())

        // Create a legacy JSON without initConfig field
        val legacyJson =
            """
            {
              "name": "legacy-cluster",
              "default": {
                "version": "3.11.10",
                "javaVersion": "8"
              },
              "nodes": {},
              "versions": {
                "cassandra": "3.11.10"
              }
            }
            """.trimIndent()

        stateFile.writeText(legacyJson)

        // Should load without throwing an exception
        val loadedState = manager.load()

        assertThat(loadedState.name).isEqualTo("legacy-cluster")
        assertThat(loadedState.default.version).isEqualTo("3.11.10")
        assertThat(loadedState.initConfig).isNull()
    }

    @Test
    fun `ClusterState should load state with partial InitConfig`(
        @TempDir tempDir: File,
    ) {
        // Set the file path to use temp directory
        val stateFile = File(tempDir, "state.json")
        val manager = ClusterStateManager(stateFile, FlatInitConfigModule())

        // Create JSON with partial InitConfig (missing some fields)
        val partialJson =
            """
            {
              "name": "partial-cluster",
              "default": {},
              "nodes": {},
              "versions": {},
              "initConfig": {
                "region": "ap-southeast-1",
                "name": "partial-cluster",
                "dbInstances": 5
              }
            }
            """.trimIndent()

        stateFile.writeText(partialJson)

        // Should load and fill in missing fields with defaults
        val loadedState = manager.load()

        assertThat(loadedState.name).isEqualTo("partial-cluster")
        assertThat(loadedState.initConfig).isNotNull

        val config = loadedState.initConfig!!
        // Provided values should be preserved
        assertThat(config.region).isEqualTo("ap-southeast-1")
        assertThat(config.name).isEqualTo("partial-cluster")
        assertThat(config.dbInstances).isEqualTo(5)

        // Missing values should use defaults
        assertThat(config.stressInstances).isEqualTo(0)
        assertThat(config.instanceType).isEqualTo(Constants.InstanceTypes.DB)
        assertThat(config.controlInstances).isEqualTo(1)
        assertThat(config.controlInstanceType).isEqualTo(Constants.InstanceTypes.CONTROL)
    }

    @Test
    fun `saved InitConfig with no recorded cni loads as Flannel even though Cilium is the default`(
        @TempDir tempDir: File,
    ) {
        // A state file written before the cni field existed describes a cluster that runs Flannel.
        // Filling the missing field from the constructor default (Cilium) would make the
        // observability stack render Cilium scrape jobs on a Flannel cluster.
        val stateFile = File(tempDir, "state.json")
        stateFile.writeText(
            """
            {
              "name": "pre-cilium",
              "initConfig": { "region": "us-west-2" }
            }
            """.trimIndent(),
        )

        val loaded = ClusterStateManager(stateFile, FlatInitConfigModule()).load()

        assertThat(InitConfig(target = AwsInitConfig()).cni).isEqualTo(CniMode.Cilium)
        assertThat(loaded.initConfig?.cni).isEqualTo(CniMode.Flannel)
    }

    @Test
    fun `a state written before tenants existed reads as the default tenant`(
        @TempDir tempDir: File,
    ) {
        val stateFile = File(tempDir, "state.json")
        stateFile.writeText(
            """
            {
              "name": "pre-tenant",
              "initConfig": { "region": "us-west-2" }
            }
            """.trimIndent(),
        )

        assertThat(ClusterStateManager(stateFile, FlatInitConfigModule()).load().tenant()).isEqualTo("default")
    }

    @Test
    fun `a state with no init config reads as the default tenant`(
        @TempDir tempDir: File,
    ) {
        val stateFile = File(tempDir, "state.json")
        stateFile.writeText("""{ "name": "no-init" }""")

        assertThat(ClusterStateManager(stateFile, FlatInitConfigModule()).load().tenant()).isEqualTo("default")
    }

    @Test
    fun `a recorded tenant survives a save and load`(
        @TempDir tempDir: File,
    ) {
        val stateFile = File(tempDir, "state.json")
        val manager = ClusterStateManager(stateFile, FlatInitConfigModule())
        manager.replace(ClusterState(name = "c", initConfig = InitConfig(target = AwsInitConfig(), tenant = "acme")))

        assertThat(manager.load().tenant()).isEqualTo("acme")
    }

    /**
     * Only `init` checks the tenant, but the value is read back from state.json and put into
     * `-Dpyroscope.tenant.id=...` in JAVA_TOOL_OPTIONS and into S3 keys. A hand-edited tenant with a
     * space would add tokens to the JVM options, so it is refused where it is read.
     */
    @Test
    fun `a tenant in state json that breaks the tenant rule is refused, naming it`(
        @TempDir tempDir: File,
    ) {
        val stateFile = File(tempDir, "state.json")
        stateFile.writeText("""{ "name": "edited", "initConfig": { "tenant": "acme -Dx=y" } }""")
        val state = ClusterStateManager(stateFile, FlatInitConfigModule()).load()

        assertThatThrownBy { state.tenant() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("acme -Dx=y")
    }

    @Test
    fun `a tenant of the longest allowed length is read back`() {
        val longest = "a" + "b".repeat(62)
        val state = ClusterState(name = "c", initConfig = InitConfig(target = AwsInitConfig(), tenant = longest))

        assertThat(state.tenant()).isEqualTo(longest)
    }

    @Test
    fun `saved InitConfig with a recorded cni keeps it`(
        @TempDir tempDir: File,
    ) {
        val stateFile = File(tempDir, "state.json")
        val manager = ClusterStateManager(stateFile, FlatInitConfigModule())
        manager.replace(ClusterState(name = "c", initConfig = InitConfig(target = AwsInitConfig(), cni = CniMode.Cilium)))

        assertThat(manager.load().initConfig?.cni).isEqualTo(CniMode.Cilium)
    }

    @Test
    fun `ClusterState should handle state file with extra unknown fields`(
        @TempDir tempDir: File,
    ) {
        // Set the file path to use temp directory
        val stateFile = File(tempDir, "state.json")
        val manager = ClusterStateManager(stateFile, FlatInitConfigModule())

        // Create JSON with extra fields that don't exist in current schema
        val jsonWithExtraFields =
            """
            {
              "name": "future-cluster",
              "default": {},
              "nodes": {},
              "versions": {},
              "futureField": "some value",
              "anotherNewField": 123,
              "initConfig": {
                "region": "us-east-1",
                "name": "future-cluster",
                "dbInstances": 3,
                "someNewConfigField": "ignored"
              }
            }
            """.trimIndent()

        stateFile.writeText(jsonWithExtraFields)

        // Should load without errors, ignoring unknown fields
        val loadedState = manager.load()

        assertThat(loadedState.name).isEqualTo("future-cluster")
        assertThat(loadedState.initConfig).isNotNull
        assertThat(loadedState.initConfig!!.region).isEqualTo("us-east-1")
    }

    @Test
    fun `ClusterState should save and load hosts correctly`(
        @TempDir tempDir: File,
    ) {
        val stateFile = File(tempDir, "state.json")
        val manager = ClusterStateManager(stateFile, FlatInitConfigModule())

        // Create test hosts
        val cassandraHosts =
            listOf(
                ClusterHost(
                    publicIp = "54.1.2.3",
                    privateIp = "10.0.1.10",
                    alias = "db0",
                    availabilityZone = "us-west-2a",
                ),
                ClusterHost(
                    publicIp = "54.1.2.4",
                    privateIp = "10.0.1.11",
                    alias = "db1",
                    availabilityZone = "us-west-2b",
                ),
            )

        val controlHosts =
            listOf(
                ClusterHost(
                    publicIp = "54.1.2.5",
                    privateIp = "10.0.1.20",
                    alias = "control0",
                    availabilityZone = "us-west-2a",
                ),
            )

        val hosts =
            mapOf(
                ServerType.Database to cassandraHosts,
                ServerType.Control to controlHosts,
            )

        // Create and save ClusterState with hosts
        val state =
            ClusterState(
                name = "test-cluster",
                hosts = hosts,
            )
        manager.replace(state)

        // Load it back
        val loadedState = manager.load()

        // Verify hosts were preserved
        assertThat(loadedState.hosts).hasSize(2)
        assertThat(loadedState.hosts[ServerType.Database]).hasSize(2)
        assertThat(loadedState.hosts[ServerType.Control]).hasSize(1)

        val loadedDb = loadedState.hosts.getValue(ServerType.Database)
        assertThat(loadedDb[0].publicIp).isEqualTo("54.1.2.3")
        assertThat(loadedDb[0].privateIp).isEqualTo("10.0.1.10")
        assertThat(loadedDb[0].alias).isEqualTo("db0")
        assertThat(loadedDb[0].availabilityZone).isEqualTo("us-west-2a")

        val loadedControl = loadedState.hosts.getValue(ServerType.Control)
        assertThat(loadedControl[0].publicIp).isEqualTo("54.1.2.5")
        assertThat(loadedControl[0].alias).isEqualTo("control0")
    }

    @Test
    fun `ClusterState should track infrastructure status`(
        @TempDir tempDir: File,
    ) {
        val stateFile = File(tempDir, "state.json")
        val manager = ClusterStateManager(stateFile, FlatInitConfigModule())

        val state =
            ClusterState(
                name = "test-cluster",
            )

        // Initially UNKNOWN
        assertThat(state.infrastructureStatus).isEqualTo(InfrastructureStatus.UNKNOWN)
        assertThat(state.isInfrastructureUp()).isFalse()

        // Mark as UP
        state.markInfrastructureUp()
        manager.replace(state)
        assertThat(state.infrastructureStatus).isEqualTo(InfrastructureStatus.UP)
        assertThat(state.isInfrastructureUp()).isTrue()

        // Load from file and verify status persisted
        val loadedState = manager.load()
        assertThat(loadedState.infrastructureStatus).isEqualTo(InfrastructureStatus.UP)
        assertThat(loadedState.isInfrastructureUp()).isTrue()

        // Mark as DOWN
        loadedState.markInfrastructureDown()
        manager.replace(loadedState)
        assertThat(loadedState.infrastructureStatus).isEqualTo(InfrastructureStatus.DOWN)
        assertThat(loadedState.isInfrastructureUp()).isFalse()

        // Verify DOWN status persisted
        val finalState = manager.load()
        assertThat(finalState.infrastructureStatus).isEqualTo(InfrastructureStatus.DOWN)
        assertThat(finalState.isInfrastructureUp()).isFalse()
    }

    @Test
    fun `bringing the infrastructure up clears the recorded tail flush`() {
        val state =
            ClusterState(
                name = "test-cluster",
                tailFlush =
                    TailFlushRecord(
                        mapOf(
                            TailSignal.LOGS to SavedSignal(Instant.parse("2026-09-26T12:00:00Z")),
                            TailSignal.METRICS to SavedSignal(Instant.parse("2026-09-26T12:00:01Z")),
                        ),
                    ),
            )

        state.markInfrastructureUp()

        // `up` starts Loki and Mimir again, so their new data is not in S3 and the next `down` must flush it.
        assertThat(state.tailFlush).isNull()
    }

    @Test
    fun `updateHosts should update hosts and timestamp`(
        @TempDir tempDir: File,
    ) {
        val stateFile = File(tempDir, "state.json")
        val manager = ClusterStateManager(stateFile, FlatInitConfigModule())

        val state =
            ClusterState(
                name = "test-cluster",
            )
        manager.replace(state)

        val originalTimestamp = state.lastAccessedAt

        // Wait a moment to ensure timestamp changes
        Thread.sleep(10)

        val hosts =
            mapOf(
                ServerType.Database to
                    listOf(
                        ClusterHost(
                            publicIp = "54.1.2.3",
                            privateIp = "10.0.1.10",
                            alias = "db0",
                            availabilityZone = "us-west-2a",
                        ),
                    ),
            )

        state.updateHosts(hosts)
        manager.replace(state)

        // Verify timestamp was updated
        assertThat(state.lastAccessedAt).isAfter(originalTimestamp)

        // Verify hosts were saved
        val loadedState = manager.load()
        assertThat(loadedState.hosts).hasSize(1)
        assertThat(loadedState.hosts[ServerType.Database]).hasSize(1)
    }

    @Test
    fun `getControlHost should return first control host`() {
        // Test with no control hosts
        val stateNoControl =
            ClusterState(
                name = "test-cluster",
            )
        assertThat(stateNoControl.getControlHost()).isNull()

        // Test with control hosts
        val controlHost =
            ClusterHost(
                publicIp = "54.1.2.5",
                privateIp = "10.0.1.20",
                alias = "control0",
                availabilityZone = "us-west-2a",
            )

        val stateWithControl =
            ClusterState(
                name = "test-cluster",
                hosts =
                    mapOf(
                        ServerType.Control to listOf(controlHost),
                    ),
            )

        val retrieved = stateWithControl.getControlHost()
        assertThat(retrieved).isNotNull
        assertThat(retrieved!!.publicIp).isEqualTo("54.1.2.5")
        assertThat(retrieved.alias).isEqualTo("control0")
    }

    @Test
    fun `validateHostsMatch should detect matching hosts`() {
        val hosts1 =
            mapOf(
                ServerType.Database to
                    listOf(
                        ClusterHost("54.1.2.3", "10.0.1.10", "db0", "us-west-2a"),
                        ClusterHost("54.1.2.4", "10.0.1.11", "db1", "us-west-2b"),
                    ),
                ServerType.Control to
                    listOf(
                        ClusterHost("54.1.2.5", "10.0.1.20", "control0", "us-west-2a"),
                    ),
            )

        val state =
            ClusterState(
                name = "test-cluster",
                hosts = hosts1,
            )

        // Same hosts should match
        assertThat(state.validateHostsMatch(hosts1)).isTrue()

        // Hosts with different private IPs but same public IPs and aliases should match
        val hosts2 =
            mapOf(
                ServerType.Database to
                    listOf(
                        ClusterHost("54.1.2.3", "10.0.2.10", "db0", "us-west-2a"),
                        ClusterHost("54.1.2.4", "10.0.2.11", "db1", "us-west-2b"),
                    ),
                ServerType.Control to
                    listOf(
                        ClusterHost("54.1.2.5", "10.0.2.20", "control0", "us-west-2a"),
                    ),
            )
        assertThat(state.validateHostsMatch(hosts2)).isTrue()
    }

    @Test
    fun `validateHostsMatch should detect mismatched hosts`() {
        val hosts1 =
            mapOf(
                ServerType.Database to
                    listOf(
                        ClusterHost("54.1.2.3", "10.0.1.10", "db0", "us-west-2a"),
                    ),
            )

        val state =
            ClusterState(
                name = "test-cluster",
                hosts = hosts1,
            )

        // Different public IP should not match
        val hostsDifferentIP =
            mapOf(
                ServerType.Database to
                    listOf(
                        ClusterHost("54.9.9.9", "10.0.1.10", "db0", "us-west-2a"),
                    ),
            )
        assertThat(state.validateHostsMatch(hostsDifferentIP)).isFalse()

        // Different alias should not match
        val hostsDifferentAlias =
            mapOf(
                ServerType.Database to
                    listOf(
                        ClusterHost("54.1.2.3", "10.0.1.10", "cassandra99", "us-west-2a"),
                    ),
            )
        assertThat(state.validateHostsMatch(hostsDifferentAlias)).isFalse()

        // Different server types should not match
        val hostsDifferentType =
            mapOf(
                ServerType.Stress to
                    listOf(
                        ClusterHost("54.1.2.3", "10.0.1.10", "db0", "us-west-2a"),
                    ),
            )
        assertThat(state.validateHostsMatch(hostsDifferentType)).isFalse()

        // Different count should not match
        val hostsMoreHosts =
            mapOf(
                ServerType.Database to
                    listOf(
                        ClusterHost("54.1.2.3", "10.0.1.10", "db0", "us-west-2a"),
                        ClusterHost("54.1.2.4", "10.0.1.11", "db1", "us-west-2b"),
                    ),
            )
        assertThat(state.validateHostsMatch(hostsMoreHosts)).isFalse()
    }

    @Test
    fun `ClusterState should have unique clusterId`() {
        val state1 =
            ClusterState(
                name = "cluster1",
            )

        val state2 =
            ClusterState(
                name = "cluster2",
            )

        // Each cluster should have a unique ID
        assertThat(state1.clusterId).isNotEqualTo(state2.clusterId)
    }

    @Test
    fun `ClusterState should preserve clusterId on save and load`(
        @TempDir tempDir: File,
    ) {
        val stateFile = File(tempDir, "state.json")
        val manager = ClusterStateManager(stateFile, FlatInitConfigModule())

        val originalState =
            ClusterState(
                name = "test-cluster",
            )
        val originalId = originalState.clusterId
        manager.replace(originalState)

        val loadedState = manager.load()
        assertThat(loadedState.clusterId).isEqualTo(originalId)
    }

    @Test
    fun `ClusterState should handle timestamp fields correctly`(
        @TempDir tempDir: File,
    ) {
        val stateFile = File(tempDir, "state.json")
        val manager = ClusterStateManager(stateFile, FlatInitConfigModule())

        val beforeCreate = Instant.now()
        Thread.sleep(10)

        val state =
            ClusterState(
                name = "test-cluster",
            )

        Thread.sleep(10)
        val afterCreate = Instant.now()

        // createdAt and lastAccessedAt should be set
        assertThat(state.createdAt).isBetween(beforeCreate, afterCreate)
        assertThat(state.lastAccessedAt).isBetween(beforeCreate, afterCreate)

        manager.replace(state)
        val loadedState = manager.load()

        // Timestamps should be preserved
        assertThat(loadedState.createdAt).isEqualTo(state.createdAt)
        assertThat(loadedState.lastAccessedAt).isEqualTo(state.lastAccessedAt)
    }

    @Test
    fun `ClusterState should load legacy state without new fields`(
        @TempDir tempDir: File,
    ) {
        val stateFile = File(tempDir, "state.json")
        val manager = ClusterStateManager(stateFile, FlatInitConfigModule())

        // Create legacy JSON without new fields
        val legacyJson =
            """
            {
              "name": "legacy-cluster",
              "default": {},
              "nodes": {},
              "versions": {}
            }
            """.trimIndent()

        stateFile.writeText(legacyJson)

        // Should load without errors and use defaults
        val loadedState = manager.load()

        assertThat(loadedState.name).isEqualTo("legacy-cluster")
        assertThat(loadedState.infrastructureStatus).isEqualTo(InfrastructureStatus.UNKNOWN)
        assertThat(loadedState.hosts).isEmpty()
        assertThat(loadedState.clusterId).isNotEmpty()
    }

    @Test
    fun `ClusterState should save and load tailscaleAuthKeyId`(
        @TempDir tempDir: File,
    ) {
        val stateFile = File(tempDir, "state.json")
        val manager = ClusterStateManager(stateFile, FlatInitConfigModule())

        val state =
            ClusterState(
                name = "test-cluster",
            )
        state.updateTailscaleAuthKeyId("tskey-auth-abc123")
        manager.replace(state)

        val loadedState = manager.load()
        assertThat(loadedState.tailscaleAuthKeyId).isEqualTo("tskey-auth-abc123")

        // Clear and verify null roundtrip
        loadedState.updateTailscaleAuthKeyId(null)
        manager.replace(loadedState)

        val clearedState = manager.load()
        assertThat(clearedState.tailscaleAuthKeyId).isNull()
    }

    @Test
    fun `storagePath is the cluster's prefix in the account bucket`() {
        val state =
            ClusterState(
                name = "test-cluster",
                s3Bucket = "easy-db-lab-test-abc12345",
                clusterId = "test-id",
            )

        val path = state.storagePath()

        assertThat(path.bucket).isEqualTo("easy-db-lab-test-abc12345")
        assertThat(path.toString()).isEqualTo("easy-db-lab-test-abc12345/clusters/test-cluster-test-id")
    }

    @Test
    fun `dataBucketName should return correct bucket name`() {
        val state =
            ClusterState(
                name = "test-cluster",
                clusterId = "abc-123-def",
            )

        assertThat(state.dataBucketName()).isEqualTo("easy-db-lab-data-abc-123-def")
    }

    @Test
    fun `dataBucket should default to empty string`() {
        val state =
            ClusterState(
                name = "test-cluster",
            )

        assertThat(state.dataBucket).isEmpty()
    }

    @Test
    fun `dataBucket should be saved and loaded`(
        @TempDir tempDir: File,
    ) {
        val stateFile = File(tempDir, "state.json")
        val manager = ClusterStateManager(stateFile, FlatInitConfigModule())

        val state =
            ClusterState(
                name = "test-cluster",
                dataBucket = "easy-db-lab-data-test-id",
            )
        manager.replace(state)

        val loadedState = manager.load()
        assertThat(loadedState.dataBucket).isEqualTo("easy-db-lab-data-test-id")
    }

    @Test
    fun `s3Path extension function should throw when s3Bucket not configured`() {
        val state =
            ClusterState(
                name = "test-cluster",
                s3Bucket = null,
            )

        assertThatThrownBy { state.storagePath() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("Storage bucket not configured")
    }
}
