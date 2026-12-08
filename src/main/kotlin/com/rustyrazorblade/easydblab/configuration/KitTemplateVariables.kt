package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.configuration.aws.openSearchDomain
import java.io.File

/**
 * The variables for a kit of [state]'s cluster: [TemplateVariables.from], plus the endpoint of the
 * cluster's managed OpenSearch domain, which the neutral builder cannot read because the domain is
 * part of the target's infrastructure. `OPENSEARCH_ENDPOINT` is empty when the cluster has none.
 */
fun kitTemplateVariables(
    state: ClusterState,
    workspace: File,
    kitName: String,
    storageSize: String,
    kitStore: KitStore,
): TemplateVariables =
    TemplateVariables
        .from(state, workspace, kitName, storageSize, kitStore)
        .copy(opensearchEndpoint = state.openSearchDomain?.endpoint.orEmpty())
