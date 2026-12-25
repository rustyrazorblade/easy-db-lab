package com.rustyrazorblade.easydblab.configuration

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * [BuiltInCassandra] is the one rule for the reserved `cassandra` kit-ref target: every db node's
 * private IP, sorted, the region as the datacenter, port 9042, and only while Cassandra is recorded
 * as running.
 */
class BuiltInCassandraTest {
    private fun host(
        alias: String,
        publicIp: String,
        privateIp: String,
    ) = ClusterHost(publicIp = publicIp, privateIp = privateIp, alias = alias, availabilityZone = "us-west-2a", instanceId = "i-$alias")

    private fun state(
        dbHosts: List<ClusterHost> = listOf(host("db0", "54.0.0.2", "10.0.1.6"), host("db1", "54.0.0.1", "10.0.1.5")),
        runningKits: Set<String> = setOf("cassandra"),
    ) = ClusterState(
        name = "c",
        target = Target("default", FakeLocation(region = "eu-west-1")),
        hosts = mapOf(ServerType.Database to dbHosts),
        runningKits = runningKits,
    )

    @Test
    fun contactIsSortedPrivateIpsAndRegionDc() {
        assertThat(state().builtInCqlContact()).isEqualTo(CqlContact(hosts = listOf("10.0.1.5", "10.0.1.6"), datacenter = "eu-west-1"))
    }

    @Test
    fun notRunningIsUnavailableWithStartRemedy() {
        assertThat(BuiltInCassandra.datastore(state(runningKits = emptySet())))
            .isEqualTo(ClusterDatastore.Unavailable(reason = "Cassandra is not running", remedy = "Run 'cassandra start'"))
    }

    @Test
    fun noDbHostsIsUnavailable() {
        assertThat(BuiltInCassandra.datastore(state(dbHosts = emptyList())))
            .isEqualTo(ClusterDatastore.Unavailable(reason = "no db nodes in this cluster", remedy = "Create the cluster with db nodes"))
    }

    @Test
    fun runningGivesCqlOn9042() {
        assertThat(BuiltInCassandra.datastore(state()))
            .isEqualTo(ClusterDatastore.Cql(hosts = listOf("10.0.1.5", "10.0.1.6"), port = 9042, datacenter = "eu-west-1"))
    }
}
