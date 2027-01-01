package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.ClusterDatastore
import com.rustyrazorblade.easydblab.configuration.ClusterDatastores
import com.rustyrazorblade.easydblab.configuration.ClusterState

/**
 * Turns a kit's kit-ref args into the `<prefix>_*` vars its phases see.
 *
 * Each kit-ref arg is resolved on its own, under its own prefix, from the value `kit install`
 * recorded for it:
 * - A blank or absent value injects nothing and reads nothing.
 * - An installed kit ([KitRef.Installed]) is read from its workspace directory by [endpointResolver].
 * - A reserved datastore ([KitRef.Reserved]) is resolved by the deployment target's [datastores],
 *   and its vars are built by [EndpointVars], as a kit's are, so the names cannot drift.
 *
 * It is the one owner of that rule; `KitEnvironmentBuilder` only layers the result over its environment.
 */
class KitRefVars(
    private val endpointResolver: KitEndpointResolver,
    private val datastores: ClusterDatastores,
    private val workspace: Context,
) {
    /**
     * The vars of every kit-ref arg of [config], from the recorded values [resolvedArgs], for the
     * cluster [state]. With [UnservedEndpoints.FAIL] a target that does not serve throws; with
     * [UnservedEndpoints.OMIT] (a teardown phase) its vars are left out and a reserved target's
     * provider is not asked at all.
     *
     * @throws TargetEndpointNotServedException when a target does not serve and [unserved] is FAIL
     * @throws IllegalArgumentException when a recorded value is not a kit name
     */
    fun resolve(
        config: KitConfig,
        resolvedArgs: Map<String, String>,
        state: ClusterState,
        unserved: UnservedEndpoints,
    ): Map<String, String> =
        config.kitRefArgs
            .flatMap { arg ->
                val value = resolvedArgs[arg.variable]?.takeIf { it.isNotBlank() }
                when (value) {
                    null -> emptyMap()
                    else -> varsFor(KitRef.parse(value), arg.prefix, state, unserved)
                }.toList()
            }
            // No key is dropped here: KitConfig refuses two kit-ref args with the same prefix, so
            // each arg's vars carry a prefix no other arg uses.
            .toMap()

    private fun varsFor(
        ref: KitRef,
        prefix: String,
        state: ClusterState,
        unserved: UnservedEndpoints,
    ): Map<String, String> =
        when (ref) {
            is KitRef.Installed -> endpointResolver.resolveTargetVars(workspace.workspaceFile(ref.name), state, unserved, prefix)
            is KitRef.Reserved ->
                when (unserved) {
                    UnservedEndpoints.OMIT -> emptyMap()
                    UnservedEndpoints.FAIL -> reservedVars(ref, prefix, state)
                }
        }

    private fun reservedVars(
        ref: KitRef.Reserved,
        prefix: String,
        state: ClusterState,
    ): Map<String, String> =
        when (val found = datastores.resolve(state, ref.datastore)) {
            is ClusterDatastore.Cql -> EndpointVars.cql(prefix, found.hosts, found.port, found.datacenter)
            is ClusterDatastore.OpenSearch -> EndpointVars.openSearch(prefix, found.url, found.signing, found.region)
            is ClusterDatastore.Unavailable ->
                throw TargetEndpointNotServedException(
                    targetKit = ref.datastore.wireName,
                    endpointName = ref.endpointType.name.lowercase(),
                    reason = found.reason,
                    remedy = found.remedy,
                )
        }
}
