package com.rustyrazorblade.easydblab.services.kit

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.services.InstallStep
import com.rustyrazorblade.easydblab.services.KitConfig
import com.rustyrazorblade.easydblab.services.KitProcessEnvironment
import com.rustyrazorblade.easydblab.services.StepExecutionContext
import com.rustyrazorblade.easydblab.services.WorkloadStepExecutor
import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.File
import java.io.IOException

/**
 * Runs a kit phase: its typed steps, or else its `bin/` script, the same way for both, between
 * the `ScriptStarted` and `ScriptFinished` events.
 *
 * Shell steps and phase scripts run through [KitProcessEnvironment], so they get the workspace
 * tool wrappers and the absolute workspace kubeconfig.
 *
 * The step executor reaches the cluster, so it is built from [workloadStepExecutorSupplier] only
 * when a phase runs typed steps, and at most once: a script phase builds none.
 */
class KitPhaseRunner(
    workloadStepExecutorSupplier: () -> WorkloadStepExecutor,
    private val kitProcessEnvironment: KitProcessEnvironment,
    private val workloadGuard: KitWorkloadGuard,
    private val eventBus: EventBus,
) {
    private val workloadStepExecutor by lazy(workloadStepExecutorSupplier)

    /**
     * Runs the phase [request] asks for and returns its exit code. Uninstalling a kit that is
     * still running first runs its `stop` phase, stop wait included, and a failed stop ends the
     * run. A kit's uninstall steps remove what `install` created (an operator, Keeper), not the
     * workload `start` created, whose objects would otherwise be orphaned, with finalizers that a
     * removed operator can no longer process. An `uninstall` of a kit with no uninstall phase
     * removes the kit directory only. Any other phase the kit does not declare is an error.
     */
    fun runRequested(
        request: KitPhaseRequest,
        config: KitConfig,
        env: Map<String, String>,
    ): Int {
        val phase = request.requestedPhase
        if (stopsBeforeUninstall(request, config)) {
            val stopExitCode = run(request, Constants.Kit.PHASE_STOP, config, env)
            if (stopExitCode != 0) return stopExitCode
        }
        return when {
            request.kit.hasPhase(config, phase) -> run(request, phase, config, env)
            phase == Constants.Kit.PHASE_UNINSTALL -> removeKitDirectory(request.kit, phase)
            else -> error("No typed phase or script found for '$phase' in kit '${request.kit.name}'")
        }
    }

    /**
     * Runs [phase], reports it, and returns its exit code. A phase that succeeded still fails when
     * it was a `stop` or `uninstall` whose workload did not leave (see [KitWorkloadGuard.workloadLeft]).
     */
    fun run(
        request: KitPhaseRequest,
        phase: String,
        config: KitConfig,
        env: Map<String, String>,
    ): Int {
        val kit = request.kit
        eventBus.emit(Event.Kit.ScriptStarted(kit = kit.name, script = phase))
        val typedSteps = config.stepsForPhase(phase)
        val stepsExitCode =
            if (typedSteps.isNotEmpty()) {
                executeTypedSteps(request, phase, typedSteps, env)
            } else {
                val script = kit.script(phase) ?: error("No script for '$phase' in kit '${kit.name}'")
                executeScript(request, script, env)
            }
        val exitCode =
            when {
                stepsExitCode != 0 -> stepsExitCode
                workloadGuard.workloadLeft(kit, phase, config) -> 0
                else -> Constants.ExitCodes.ERROR
            }
        eventBus.emit(Event.Kit.ScriptFinished(kit = kit.name, script = phase, exitCode = exitCode))
        return exitCode
    }

    private fun stopsBeforeUninstall(
        request: KitPhaseRequest,
        config: KitConfig,
    ): Boolean =
        request.requestedPhase == Constants.Kit.PHASE_UNINSTALL &&
            request.kit.name in request.state.runningKits &&
            request.kit.hasPhase(config, Constants.Kit.PHASE_STOP)

    /**
     * Removes the directory of a kit with no uninstall phase, between the two script events. When
     * the delete fails, a subscriber that saw the start sees the end too, before the failure
     * propagates.
     */
    private fun removeKitDirectory(
        kit: KitDirectory,
        phase: String,
    ): Int {
        println("Warning: no uninstall phase configured for '${kit.name}' — removing local directory only")
        eventBus.emit(Event.Kit.ScriptStarted(kit = kit.name, script = phase))
        try {
            kit.deleteTree()
        } catch (e: IOException) {
            eventBus.emit(Event.Kit.ScriptFinished(kit = kit.name, script = phase, exitCode = Constants.ExitCodes.ERROR))
            throw e
        }
        eventBus.emit(Event.Kit.ScriptFinished(kit = kit.name, script = phase, exitCode = 0))
        return 0
    }

    private fun executeTypedSteps(
        request: KitPhaseRequest,
        phase: String,
        steps: List<InstallStep>,
        env: Map<String, String>,
    ): Int {
        // The step executor has already reported a failed step as a typed event; rethrowing it
        // would have the command executor print it again as a raw exception.
        return workloadStepExecutor
            .execute(
                steps = steps,
                phase = phase,
                context =
                    StepExecutionContext(
                        kitName = request.kit.name,
                        clusterState = request.state,
                        variables = env,
                        kitDir = request.kit.dir,
                        workspaceDir = request.workspace,
                    ),
            ).fold(
                onSuccess = { 0 },
                onFailure = { e ->
                    log.debug(e) { "${request.kit.name} $phase failed" }
                    Constants.ExitCodes.ERROR
                },
            )
    }

    private fun executeScript(
        request: KitPhaseRequest,
        scriptFile: File,
        env: Map<String, String>,
    ): Int =
        kitProcessEnvironment
            .applyTo(
                ProcessBuilder(scriptFile.absolutePath).directory(request.workspace).inheritIO(),
                request.workspace,
                env,
            ).start()
            .waitFor()

    private companion object {
        private val log = KotlinLogging.logger {}
    }
}
