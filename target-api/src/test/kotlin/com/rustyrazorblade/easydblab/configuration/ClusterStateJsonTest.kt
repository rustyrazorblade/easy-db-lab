package com.rustyrazorblade.easydblab.configuration

import kotlinx.serialization.SerializationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.time.Instant

/**
 * How [ClusterStateManager] writes and reads each type of `state.json`, on the [FakeLocation] target.
 *
 * A state saves and loads back equal, a key an earlier release did not write loads as its default,
 * and a missing required key fails naming the key and the file. Root's `ClusterStateGoldenTest`
 * checks the AWS target against files earlier releases wrote.
 */
class ClusterStateJsonTest {
    @Test
    fun `a state with every field set saves and loads back equal`(
        @TempDir dir: File,
    ) {
        val manager = ClusterStateManager(File(dir, CLUSTER_STATE), fakeStateFormat())
        val state = fullState()

        manager.replace(state)

        assertThat(manager.load()).isEqualTo(state)
    }

    @Test
    fun `a state that records only the required keys loads every other field as its default`(
        @TempDir dir: File,
    ) {
        val file = File(dir, CLUSTER_STATE).apply { writeText(SPARSE_STATE) }

        val state = ClusterStateManager(file, fakeStateFormat()).load()

        assertThat(state.default).isEqualTo(NodeState())
        assertThat(
            state.nodes
                .getValue("db0")
                .installed
                .getValue("5.0"),
        ).isEqualTo(InstalledVersion())
        assertThat(
            state.hosts
                .getValue(ServerType.Database)
                .single()
                .instanceId,
        ).isEmpty()
        assertThat(state.target).isEqualTo(Target("default", FakeLocation()))
        // An initConfig that records no cni was written before Cilium became the default.
        assertThat(state.initConfig).isEqualTo(InitConfig(target = FakeInitConfig(), cni = CniMode.Flannel))
        assertThat(state.tailFlush).isEqualTo(TailFlushRecord())
        assertThat(state.clusterId).isNotBlank()
        assertThat(state.infrastructureStatus).isEqualTo(InfrastructureStatus.UNKNOWN)
        assertThat(state.stressJobCounter).isZero()
        assertThat(state.networkMode).isEqualTo(NetworkMode.Socks)
        assertThat(state.runningKits).isEmpty()
        assertThat(state.backupHashes).isEmpty()
        assertThat(state.accountBucketRegion).isEmpty()
    }

    @Test
    fun `a state missing a required key fails at load, naming the key and the file`(
        @TempDir dir: File,
    ) {
        val file = File(dir, CLUSTER_STATE).apply { writeText("""{"name":"x","target":{"profile":"default"}}""") }

        assertThatThrownBy { ClusterStateManager(file, fakeStateFormat()).load() }
            .isInstanceOf(SerializationException::class.java)
            .hasMessageContaining("location")
            .hasMessageContaining(file.absolutePath)
    }

    private fun fullState(): ClusterState {
        val installed =
            InstalledVersion("trunk", "21", listOf("17", "21"), "3.12", CassandraSource.GIT, "https://git", "trunk", "-Dx=1")
        val host = ClusterHost("54.0.0.1", "10.0.0.1", "db0", "us-west-2a", "i-1")
        return ClusterState(
            name = "full",
            default = NodeState("5.0", "17", mutableMapOf("5.0" to installed.copy(version = "5.0", source = CassandraSource.ASF))),
            nodes = mutableMapOf("db0" to NodeState("trunk", "21", mutableMapOf("trunk" to installed))),
            clusterId = "00000000-0000-4000-8000-000000000009",
            createdAt = Instant.parse("2026-12-01T10:00:00.123456789Z"),
            lastAccessedAt = Instant.parse("2026-12-01T11:00:00Z"),
            infrastructureStatus = InfrastructureStatus.UP,
            hosts =
                mapOf(
                    ServerType.Database to listOf(host),
                    ServerType.Stress to listOf(host.copy(alias = "app0", instanceId = "i-2")),
                    ServerType.Control to listOf(host.copy(alias = "control0", instanceId = "")),
                ),
            initConfig = InitConfig(dbInstances = 5, name = "full", cidr = "10.1.0.0/16", target = FakeInitConfig("image-1")),
            target = Target("default", FakeLocation("region-1"), FakeInfrastructure("net-1")),
            s3Bucket = "example-bucket",
            accountBucketRegion = "us-east-1",
            dataBucket = "example-data",
            backupHashes = mapOf("CONFIG" to "abc"),
            tailscaleAuthKeyId = "key-1",
            tailscaleDeviceId = "dev-1",
            stressJobCounter = 4,
            networkMode = NetworkMode.Direct,
            runningKits = setOf("presto"),
            tailFlush =
                TailFlushRecord(
                    mapOf(TailSignal.LOGS to SavedSignal(Instant.parse("2026-12-01T12:00:00Z"))),
                    Instant.parse("2026-12-01T12:00:01.5Z"),
                ),
        )
    }

    private companion object {
        /** Each object holds only its required keys. */
        val SPARSE_STATE =
            """
            {
              "name": "sparse",
              "nodes": { "db0": { "installed": { "5.0": {} } } },
              "hosts": {
                "Database": [ { "publicIp": "54.0.0.1", "privateIp": "10.0.0.1", "alias": "db0", "availabilityZone": "a" } ]
              },
              "initConfig": { "target": { "type": "fake" } },
              "target": { "profile": "default", "location": { "type": "fake" } },
              "tailFlush": {}
            }
            """.trimIndent()
    }
}
