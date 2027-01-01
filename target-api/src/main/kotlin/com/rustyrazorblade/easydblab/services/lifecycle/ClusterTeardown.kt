package com.rustyrazorblade.easydblab.services.lifecycle

/**
 * How `down` removes what `up` made on a target. A managed target binds it in this slice; #1305
 * binds the VM target's adapter too, so the binding alone never decides the managed path.
 */
interface ClusterTeardown {
    /** Removes the resources [request] names and reports what is gone and what is left. */
    fun teardown(request: TeardownRequest): TeardownOutcome
}

/**
 * What `down` asks to remove.
 *
 * @property dryRun list what would be removed and change nothing
 * @property force skip the waits that only make a teardown tidier
 * @property scope which resources to remove
 */
data class TeardownRequest(
    val dryRun: Boolean,
    val force: Boolean,
    val scope: TeardownScope,
)

/**
 * Which resources a teardown removes. Open, so a target adds its own scope (#1305's AWS `--all`
 * and VPC id) without the neutral module naming it.
 */
interface TeardownScope

/** The cluster this workspace records, and nothing else. */
data object CurrentCluster : TeardownScope

/**
 * What a teardown did.
 *
 * @property removed each resource removed (or, on a dry run, that would be), as the user reads it
 * @property remaining each resource still there; a non-empty list fails `down`
 */
data class TeardownOutcome(
    val removed: List<String>,
    val remaining: List<String>,
)
