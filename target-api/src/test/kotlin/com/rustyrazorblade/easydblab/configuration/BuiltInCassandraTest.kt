package com.rustyrazorblade.easydblab.configuration

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Named
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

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
        target: Target? = Target("default", FakeLocation(region = "eu-west-1")),
    ) = ClusterState(
        name = "c",
        target = target,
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

    /**
     * A running Cassandra in a state that records no region, or no target at all, is unavailable
     * with a remedy; the lookup does not throw.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("statesWithoutARegion")
    fun noRegionIsUnavailableWithInitRemedy(target: Target?) {
        assertThat(BuiltInCassandra.datastore(state(target = target)))
            .isEqualTo(
                ClusterDatastore.Unavailable(
                    reason = "the cluster state records no region, so the Cassandra datacenter is unknown",
                    remedy = "Run 'init' in this workspace to record the cluster's location",
                ),
            )
    }

    /**
     * [builtInCqlContact] (the CQL session) and [BuiltInCassandra.datastore] (the kit-ref target)
     * follow one rule, so they agree on every state: the same hosts and datacenter when one is
     * found, and no contact where the datastore says why there is none.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("everyLookupCase")
    fun contactAndDatastoreAgree(state: ClusterState) {
        val datastore = BuiltInCassandra.datastore(state)
        val contact = runCatching { state.builtInCqlContact() }

        when (datastore) {
            is ClusterDatastore.Cql ->
                assertThat(contact.getOrNull()).isEqualTo(CqlContact(hosts = datastore.hosts, datacenter = datastore.datacenter))
            is ClusterDatastore.Unavailable ->
                when (state.hosts[ServerType.Database].isNullOrEmpty()) {
                    true -> assertThat(contact.getOrThrow()).isNull()
                    false ->
                        assertThat(contact.exceptionOrNull())
                            .isInstanceOf(IllegalStateException::class.java)
                            .hasMessageContaining("records no region")
                }
            is ClusterDatastore.OpenSearch -> error("the built-in Cassandra is never OpenSearch")
        }
    }

    companion object {
        @JvmStatic
        fun everyLookupCase(): List<Named<ClusterState>> {
            val test = BuiltInCassandraTest()
            return listOf(
                Named.of("found", test.state()),
                Named.of("no region", test.state(target = Target("default", FakeLocation(region = null)))),
                Named.of("no target", test.state(target = null)),
                Named.of("no db nodes", test.state(dbHosts = emptyList())),
            )
        }

        @JvmStatic
        fun statesWithoutARegion(): List<Named<Target?>> =
            listOf(
                Named.of("location without a region", Target("default", FakeLocation(region = null))),
                Named.of("no target", null),
            )
    }
}
