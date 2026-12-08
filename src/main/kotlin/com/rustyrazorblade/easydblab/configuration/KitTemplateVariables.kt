package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.aws.openSearchDomain
import com.rustyrazorblade.easydblab.kubernetes.WorkspaceKubeconfig
import com.rustyrazorblade.easydblab.profiling.pyroscopeIngestBaseUrl
import java.io.File

/**
 * The variables for a kit of [state]'s cluster rendered in [workspace], the only way to build
 * [TemplateVariables] from a cluster state. It lives in root because `OPENSEARCH_ENDPOINT` is the
 * endpoint of the cluster's managed OpenSearch domain, which is part of the target's infrastructure
 * and which the neutral [TemplateVariables] cannot name; it is empty when the cluster has none.
 *
 * `KUBECONFIG` is the workspace's absolute kubeconfig path, for typed steps and manifests; kit
 * scripts read the process `KUBECONFIG` that `KitProcessEnvironment` sets. The `STORE_*` variables
 * are [kitStore]'s, for the kit [kitName].
 */
fun kitTemplateVariables(
    state: ClusterState,
    workspace: File,
    kitName: String,
    storageSize: String,
    kitStore: KitStore,
): TemplateVariables {
    val controlHost = state.getControlHost()
    val dbNodes = state.hosts[ServerType.Database] ?: emptyList()
    val appNodes = state.hosts[ServerType.Stress] ?: emptyList()
    return TemplateVariables(
        clusterName = state.name,
        bucketName = state.dataBucket.ifBlank { state.s3Bucket.orEmpty() },
        accountBucket = state.s3Bucket.orEmpty(),
        region =
            state.target
                ?.location
                ?.region
                .orEmpty(),
        dbNodeCount = dbNodes.size,
        appNodeCount = appNodes.size,
        controlHostPublic = controlHost?.publicIp.orEmpty(),
        controlHostPrivate = controlHost?.privateIp.orEmpty(),
        storageClassWfc = Constants.K8s.LOCAL_STORAGE_WFC_CLASS,
        kitName = kitName,
        storageSize = storageSize,
        kubeconfig = WorkspaceKubeconfig.file(workspace).path,
        dbNodeIps = dbNodes.joinToString(",") { it.privateIp },
        appNodeIps = appNodes.joinToString(",") { it.privateIp },
        runningKits = state.runningKits.joinToString(","),
        // cidr is null until 'up' resolves and persists it; DEFAULT_CIDR is a safe
        // fallback because templates using VPC_CIDR only execute post-up
        vpcCidr = state.initConfig?.cidr ?: Constants.Vpc.DEFAULT_CIDR,
        opensearchEndpoint = state.openSearchDomain?.endpoint.orEmpty(),
        // Where a kit's Pyroscope agent ships profiles: the control node's server, or the
        // external stack on a redirect cluster. Every write carries the cluster's tenant.
        pyroscopeUrl = pyroscopeIngestBaseUrl(controlHost?.privateIp.orEmpty(), state.initConfig?.telemetryRedirect),
        tenant = state.tenant(),
        store = kitStore.variables(state, kitName),
    )
}
