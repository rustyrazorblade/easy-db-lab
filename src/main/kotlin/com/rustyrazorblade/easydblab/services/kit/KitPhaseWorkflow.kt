package com.rustyrazorblade.easydblab.services.kit

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.exceptions.ConfigurationException
import com.rustyrazorblade.easydblab.services.KitConfig
import com.rustyrazorblade.easydblab.services.TargetEndpointNotServedException
import io.github.oshai.kotlinlogging.KotlinLogging

/**
 * One kit phase (`easy-db-lab <kit> <phase>`) from start to end: the collision check, the
 * environment, the phase itself and what its success means for the cluster.
 *
 * The finisher and the releaser reach Grafana, the object store and the cluster, so they are built
 * from their suppliers only on the paths that use them, and at most once: a `backup` or any other
 * script phase builds neither.
 */
class KitPhaseWorkflow(
    private val environmentBuilder: KitEnvironmentBuilder,
    private val workloadGuard: KitWorkloadGuard,
    private val phaseRunner: KitPhaseRunner,
    finisherSupplier: () -> KitStartFinisher,
    releaserSupplier: () -> KitReleaser,
    private val eventBus: EventBus,
) {
    private val finisher by lazy(finisherSupplier)
    private val releaser by lazy(releaserSupplier)

    /** Runs [request] and returns the command's exit code. */
    fun run(request: KitPhaseRequest): Int {
        val kit = request.kit
        val phase = request.requestedPhase
        val config = kit.config()
        if (workloadGuard.refusesStart(request, config)) return Constants.ExitCodes.ERROR

        val env =
            try {
                environmentBuilder.build(request, config)
            } catch (e: TargetEndpointNotServedException) {
                eventBus.emit(Event.Kit.TargetNotServed(kit.name, phase, e.targetKit, e.endpointName, e.reason, e.remedy))
                return Constants.ExitCodes.ERROR
            } catch (e: ConfigurationException) {
                // Only the kit-ref target's kit.yaml throws this here; the event shows its message alone.
                eventBus.emit(Event.Kit.TargetUnusable(kit.name, phase, e.message ?: "a kit-ref target cannot be read"))
                return Constants.ExitCodes.ERROR
            }
        val kitConfig = config ?: KitConfig(name = kit.name)
        val exitCode = phaseRunner.runRequested(request, kitConfig, env)
        return if (exitCode == 0) complete(request, kitConfig) else exitCode
    }

    /**
     * Completes the requested phase after it succeeded: removes the kit directory after
     * `uninstall`, and runs the post-phase actions, which need the control node. Returns the exit
     * code.
     */
    private fun complete(
        request: KitPhaseRequest,
        config: KitConfig,
    ): Int {
        val kit = request.kit
        // The kit directory is gone before afterPhase runs, so the release after an uninstall
        // must read only the cluster state and the kit name, never a file in the kit directory.
        if (request.requestedPhase == Constants.Kit.PHASE_UNINSTALL) kit.deleteTree()
        val controlHost =
            request.state.getControlHost() ?: run {
                log.warn { "No control node found; skipping post-phase actions for ${kit.name}" }
                return 0
            }
        return afterPhase(request, config, controlHost)
    }

    private fun afterPhase(
        request: KitPhaseRequest,
        config: KitConfig,
        controlHost: ClusterHost,
    ): Int {
        val kit = request.kit
        when (request.requestedPhase) {
            Constants.Kit.PHASE_START ->
                if (!finisher.finish(request, config, controlHost)) return Constants.ExitCodes.ERROR
            Constants.Kit.PHASE_STOP -> releaser.release(kit, controlHost)
            // Uninstalling a kit that is still running removes it just as `stop` would. Its
            // metrics ConfigMaps carry `easydblab.com/kit`, which the kit's own label-scoped
            // deletes (`easydblab/kit`) do not match, so without this they, their OTel scrape
            // jobs and the runningKits entry would outlive the kit.
            Constants.Kit.PHASE_UNINSTALL -> if (kit.name in request.state.runningKits) releaser.release(kit, controlHost)
        }
        return 0
    }

    private companion object {
        private val log = KotlinLogging.logger {}
    }
}
