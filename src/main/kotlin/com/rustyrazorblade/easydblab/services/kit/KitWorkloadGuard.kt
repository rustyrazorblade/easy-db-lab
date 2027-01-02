package com.rustyrazorblade.easydblab.services.kit

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.services.KitConfig
import com.rustyrazorblade.easydblab.services.KitWorkloadProbe
import com.rustyrazorblade.easydblab.services.WorkloadPresence
import io.github.oshai.kotlinlogging.KotlinLogging

/**
 * The two checks a kit phase makes against the kit's workload in the cluster: the collision check
 * before a guarded `start`, and the wait for the workload to leave after a `stop` or `uninstall`.
 *
 * The probe reaches the cluster, so it is built from [probeSupplier] only when a check needs it,
 * and at most once: a phase that checks nothing builds none.
 */
class KitWorkloadGuard(
    probeSupplier: () -> KitWorkloadProbe,
    private val eventBus: EventBus,
) {
    private val probe by lazy(probeSupplier)

    /**
     * Collision check for `start` (typed-install-steps: `collision-check: true`, or a phase map with
     * `start: true`, guards the start phase). Returns true, after reporting the kit's running
     * objects, when [request] is a guarded start and the kit's runtime declaration finds its
     * workload already in the cluster; a failed cluster query throws.
     */
    fun refusesStart(
        request: KitPhaseRequest,
        config: KitConfig?,
    ): Boolean {
        val startIsGuarded = config?.collisionCheck?.guards(Constants.Kit.PHASE_START) == true
        if (request.requestedPhase != Constants.Kit.PHASE_START || !startIsGuarded) return false
        val kitName = request.kit.name
        return when (val presence = probe.find(kitName, requireNotNull(config).runtime).getOrThrow()) {
            is WorkloadPresence.Absent -> false
            is WorkloadPresence.Present -> {
                eventBus.emit(
                    Event.Kit.CollisionDetected(
                        kit = kitName,
                        phase = request.requestedPhase,
                        namespace = presence.namespace,
                        resources = presence.resources,
                    ),
                )
                true
            }
        }
    }

    /**
     * After a successful `stop` or `uninstall` of a kit that declares a `runtime`, waits for the
     * kit's pods to leave the cluster. Deleting a StatefulSet, Deployment or operator resource,
     * scaling a Deployment to zero, or `helm uninstall` (Presto, Trino), returns before its pods
     * have terminated, so without the wait the phase would return with the workload still
     * running, and a collision-checked `start` right after would find it and be refused. A kit
     * with no runtime declares no selector to wait on. Returns false, after reporting what is
     * left, when the workload outlives the wait, and false, after reporting the phase as
     * unverified, when the cluster cannot be queried.
     */
    fun workloadLeft(
        kit: KitDirectory,
        phase: String,
        config: KitConfig,
    ): Boolean {
        if (phase !in PHASES_THAT_REMOVE_THE_WORKLOAD) return true
        val runtime = config.runtime ?: return true
        val remaining =
            probe.awaitGone(kit.name, runtime).getOrElse { e ->
                log.warn(e) { "Could not confirm ${kit.name}'s workload left the cluster after $phase" }
                eventBus.emit(
                    Event.Kit.StopUnverified(kit = kit.name, reason = e.message ?: e.javaClass.simpleName, phase = phase),
                )
                return false
            }
        return when (remaining) {
            is WorkloadPresence.Absent -> true
            is WorkloadPresence.Present -> {
                eventBus.emit(
                    Event.Kit.StopIncomplete(
                        kit = kit.name,
                        namespace = remaining.namespace,
                        resources = remaining.resources,
                        phase = phase,
                    ),
                )
                false
            }
        }
    }

    private companion object {
        private val log = KotlinLogging.logger {}

        /** The phases that take the kit's workload out of the cluster, and so wait for its pods to go. */
        private val PHASES_THAT_REMOVE_THE_WORKLOAD = setOf(Constants.Kit.PHASE_STOP, Constants.Kit.PHASE_UNINSTALL)
    }
}
