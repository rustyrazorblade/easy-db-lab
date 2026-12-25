package com.rustyrazorblade.easydblab.configuration.aws

import com.rustyrazorblade.easydblab.common.AwsConstants
import com.rustyrazorblade.easydblab.configuration.BuiltInCassandra
import com.rustyrazorblade.easydblab.configuration.ClusterDatastore
import com.rustyrazorblade.easydblab.configuration.ClusterDatastores
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ReservedDatastore

/**
 * The AWS target's [ClusterDatastores]: the reserved kit-ref targets on an EC2 cluster.
 *
 * - `cassandra` is the built-in Cassandra on the db nodes, by the shared [BuiltInCassandra] rule.
 * - `opensearch` is the cluster's OpenSearch domain ([openSearchDomain]). It is a VPC domain with
 *   enforced HTTPS and an open access policy, so a client signs its requests with SigV4 and the
 *   node's credentials, at port 443.
 */
class AwsClusterDatastores : ClusterDatastores {
    override fun resolve(
        state: ClusterState,
        datastore: ReservedDatastore,
    ): ClusterDatastore =
        when (datastore) {
            ReservedDatastore.CASSANDRA -> BuiltInCassandra.datastore(state)
            ReservedDatastore.OPENSEARCH -> openSearch(state)
        }

    private fun openSearch(state: ClusterState): ClusterDatastore {
        val domain =
            state.openSearchDomain
                ?: return ClusterDatastore.Unavailable(
                    reason = "no OpenSearch domain",
                    remedy = "Run 'opensearch start' (or create the cluster with 'init --opensearch.enable')",
                )
        val endpoint =
            domain.endpoint
                ?: return ClusterDatastore.Unavailable(
                    reason = "OpenSearch domain ${domain.domainName} has no endpoint yet (state ${domain.state})",
                    remedy = "Wait, then run 'opensearch status' to refresh it",
                )
        return ClusterDatastore.OpenSearch(
            url = "https://$endpoint:${AwsConstants.OpenSearch.HTTPS_PORT}",
            signing = AwsConstants.OpenSearch.SIGNING,
            region = state.region(),
        )
    }
}
