package com.rustyrazorblade.easydblab.configuration

import kotlinx.serialization.Serializable

/**
 * Where a workspace's cluster lives, recorded once by `init` from the active profile's destination.
 *
 * The profile and the workspace have two lifetimes: the profile names one destination and holds its
 * credentials, and `state.json` holds the target `init` recorded from it. Every later command reads
 * the target from `state.json` and loads the profile for credentials only; the workspace/profile check
 * fails a command whose active profile no longer matches it.
 *
 * It holds no profile name: a name is local to one user, and `state.json` is the cluster's and goes
 * to the object store with every backup. The workspace's profile name is in `state.local.json`.
 *
 * @property location the destination's location, the only place the cluster's region is stored
 * @property infrastructure what `up` created at the location, or null before `up` and after `down`
 */
@Serializable
data class Target(
    val location: Location,
    val infrastructure: Infrastructure? = null,
)

/**
 * What identifies a destination: nothing secret and nothing per cluster.
 *
 * Open, not sealed, so each target module registers its own subclass under the `type` discriminator
 * and the neutral module names none. Equality is the check that a workspace still matches its
 * profile, so a subclass is a data class.
 */
interface Location {
    /** The region the destination runs clusters in, or null for a location that has no region. */
    val region: String?

    /** The location as the user reads it, its type and its place (`aws us-west-2`); never serialized. */
    val displayName: String
}

/**
 * What `up` created for one cluster at its [Location]: a VPC and its resources on AWS.
 *
 * Open for the same reason as [Location]. Per-cluster names live here, never in the location, so two
 * workspaces on one profile never share a resource.
 */
interface Infrastructure
