package com.rustyrazorblade.easydblab.configuration.aws

import com.rustyrazorblade.easydblab.configuration.BuiltInCassandra
import com.rustyrazorblade.easydblab.configuration.ClusterDatastore
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.OpenSearchClusterState
import com.rustyrazorblade.easydblab.configuration.ReservedDatastore
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.onAws
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * [AwsClusterDatastores] resolves the reserved kit-ref targets on an EC2 cluster: `cassandra` by the
 * shared built-in rule, `opensearch` from the domain the state records.
 */
class AwsClusterDatastoresTest {
    private val datastores = AwsClusterDatastores()

    private val db0 = ClusterHost("54.0.0.1", "10.0.1.5", "db0", "us-west-2a", "i-db0")

    private fun openSearchState(domain: OpenSearchClusterState?) =
        ClusterState(name = "c").onAws(region = "us-east-2", openSearchDomain = domain)

    @ParameterizedTest(name = "running: {0}")
    @ValueSource(booleans = [true, false])
    fun cassandraDelegatesToBuiltInRule(running: Boolean) {
        val state =
            ClusterState(
                name = "c",
                hosts = mapOf(ServerType.Database to listOf(db0)),
                runningKits = if (running) setOf("cassandra") else emptySet(),
            ).onAws()

        assertThat(datastores.resolve(state, ReservedDatastore.CASSANDRA)).isEqualTo(BuiltInCassandra.datastore(state))
        assertThat(datastores.resolve(state, ReservedDatastore.CASSANDRA) is ClusterDatastore.Cql).isEqualTo(running)
    }

    @Test
    fun noDomainNamesOpensearchFlag() {
        val found = datastores.resolve(openSearchState(null), ReservedDatastore.OPENSEARCH)

        assertThat(found).isEqualTo(
            ClusterDatastore.Unavailable(
                reason = "no OpenSearch domain",
                remedy = "Run 'opensearch start' (or create the cluster with 'init --opensearch.enable')",
            ),
        )
    }

    @Test
    fun nullEndpointNamesStateAndOpensearchStatus() {
        val found =
            datastores.resolve(
                openSearchState(OpenSearchClusterState("os", "id", endpoint = null, state = "Processing")),
                ReservedDatastore.OPENSEARCH,
            )

        assertThat(found).isEqualTo(
            ClusterDatastore.Unavailable(
                reason = "OpenSearch domain os has no endpoint yet (state Processing)",
                remedy = "Wait, then run 'opensearch status' to refresh it",
            ),
        )
    }

    @Test
    fun endpointGivesHttps443SigV4Region() {
        val found =
            datastores.resolve(
                openSearchState(OpenSearchClusterState("os", "id", endpoint = "vpc-os.example")),
                ReservedDatastore.OPENSEARCH,
            )

        assertThat(
            found,
        ).isEqualTo(ClusterDatastore.OpenSearch(url = "https://vpc-os.example:443", signing = "aws-sigv4", region = "us-east-2"))
    }
}
