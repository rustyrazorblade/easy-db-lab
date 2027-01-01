package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.ClusterStateManager

/**
 * The one transition every workload makes when it starts or stops: a kit phase, and
 * `cassandra start`, `restart` and `stop`.
 *
 * The record in `runningKits` comes before the hooks. A kit-ref target (the reserved `cassandra`
 * target too) is usable only while its entry is there, so a post-start hook must see it, and a
 * post-stop hook must no longer see it.
 */
class WorkloadLifecycle(
    private val clusterStateManager: ClusterStateManager,
    private val kitHookExecutor: KitHookExecutor,
) {
    /** Records [name] as running, then fires the other kits' post-start hooks for it. */
    fun started(name: String) {
        clusterStateManager.addRunningWorkload(name)
        kitHookExecutor.firePostKitStart(name)
    }

    /** Records that [name] no longer runs, then fires the other kits' post-stop hooks for it. */
    fun stopped(name: String) {
        clusterStateManager.removeRunningWorkload(name)
        kitHookExecutor.firePostKitStop(name)
    }
}
