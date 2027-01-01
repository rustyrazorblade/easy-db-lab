package com.rustyrazorblade.easydblab.services.lifecycle

import com.rustyrazorblade.easydblab.configuration.Arch
import com.rustyrazorblade.easydblab.configuration.TargetInitConfig

/**
 * How `init` and `up` make a cluster on a target whose cluster is managed by the provider, such as
 * EKS, where easy-db-lab creates no VM, runs no SSH and installs no K3s.
 *
 * It is the one port that decides the managed path: `init`, `up`, `down` and `status` take it only
 * when a target plugin's module binds this port. [ClusterTeardown] and [StatusSections] do not
 * decide it, because the VM target binds them too (#1305).
 *
 * The adapter saves what it creates through `ClusterStateManager.update`, which writes the state to
 * disk at once, so a failed [provision] leaves every name it recorded in `state.json` for `down`.
 *
 * [initSettings] is here only until #1304's `initMixins` takes it over; #1305 adds no second init hook.
 */
interface ClusterProvisioning {
    /**
     * Checks [request] against the target's rules and returns the target's init settings, before
     * any resource is made. Throws with the rule when the request breaks one.
     */
    fun initSettings(request: ManagedInitRequest): ManagedInitSettings

    /**
     * Makes the cluster the state's init settings describe, or resumes one an earlier `up` started,
     * and returns how to reach its API once its nodes are made.
     */
    fun provision(): ClusterAccess
}

/**
 * The neutral part of `init` that a managed target reads.
 *
 * @property name the cluster name the user gave
 * @property nodeCount the database node count
 * @property instanceType the database nodes' instance type
 * @property zones the zone letters the user gave (`a`, `b`), empty for the target's default
 * @property open `true` (`init --open`) opens the cluster API to every address, `false`
 *   (`init --no-open`) narrows it to this machine's address, and `null` leaves the choice to the target
 * @property tags the user's tags for every resource
 */
data class ManagedInitRequest(
    val name: String,
    val nodeCount: Int,
    val instanceType: String,
    val zones: List<String>,
    val open: Boolean?,
    val tags: Map<String, String>,
)

/**
 * What a managed target returns to `init`.
 *
 * @property target the target's own init settings, recorded under `initConfig.target`
 * @property arch the nodes' CPU architecture, recorded as the node architectures
 */
data class ManagedInitSettings(
    val target: TargetInitConfig,
    val arch: Arch,
)

/**
 * How to reach a managed cluster's API right after `up` made it.
 *
 * @property endpoint the API server's URL
 * @property caData the API server's CA certificate, base64 PEM as the provider returns it
 * @property bootstrapToken mints a short-lived token with admin rights; called again whenever a
 *   token may have expired, so root never holds one past its lifetime
 * @property nodeCount how many nodes `up` waits for to be `Ready`
 * @property allowedCidrs the addresses the API's endpoint accepts connections from, named when this
 *   machine cannot reach it
 */
class ClusterAccess(
    val endpoint: String,
    val caData: String,
    val bootstrapToken: () -> String,
    val nodeCount: Int,
    val allowedCidrs: List<String>,
)
