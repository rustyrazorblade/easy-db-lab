package com.rustyrazorblade.easydblab.services.packer

import com.rustyrazorblade.easydblab.common.messageOrString
import com.rustyrazorblade.easydblab.common.runCatchingInterruptibly
import com.rustyrazorblade.easydblab.containers.BuilderInstance
import com.rustyrazorblade.easydblab.containers.BuilderInstances

/**
 * Tears down (or keeps) a failed AMI build attempt's builders and says what became of them.
 *
 * Its answer decides whether the build may run again (see [PackerBuildAttempts]): a failed lookup or
 * terminate is [BuilderCleanup.Unresolved], because a builder may still be running and a new
 * attempt must not launch beside it. Every instance of the build is terminated, not only the
 * first, and no instance of another build is touched: [instances] lists only this build's.
 */
class BuilderCleaner(
    private val instances: BuilderInstances,
) {
    /**
     * @param plan whether to inspect the builders first, and whether to keep them for
     *   --keep-on-error instead of terminating them
     * @param inspect called with the builders found, before they are kept or terminated
     *   (diagnostics), when the plan asks for it; a throw from it is passed to [inspectFailed]
     *   and the builders are still kept or terminated
     * @param inspectFailed told why the inspection failed
     */
    fun cleanUp(
        plan: CleanupPlan,
        inspect: (builders: List<BuilderInstance>) -> Unit,
        inspectFailed: (reason: String) -> Unit,
    ): BuilderCleanup {
        val builders =
            runCatchingInterruptibly { instances.list() }
                .getOrElse { return BuilderCleanup.LookupFailed(it.messageOrString()) }
        if (builders.isEmpty()) return BuilderCleanup.NotFound
        // Diagnostics never stop the teardown: a builder left up would block every retry.
        if (plan.inspect) {
            runCatchingInterruptibly { inspect(builders) }.onFailure { inspectFailed(it.messageOrString()) }
        }
        val instanceIds = builders.map { it.id }
        if (plan.keep) return BuilderCleanup.Kept(instanceIds)
        return runCatchingInterruptibly { instances.terminate(instanceIds) }.fold(
            onSuccess = { BuilderCleanup.Terminated(instanceIds) },
            onFailure = { BuilderCleanup.TerminateFailed(instanceIds, it.messageOrString()) },
        )
    }
}
