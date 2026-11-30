package com.rustyrazorblade.easydblab.commands.install

import com.rustyrazorblade.easydblab.annotations.RequiresProxy
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.common.messageOrString
import com.rustyrazorblade.easydblab.common.runCatchingInterruptibly
import com.rustyrazorblade.easydblab.kubernetes.KubernetesPod
import com.rustyrazorblade.easydblab.services.HelmService
import com.rustyrazorblade.easydblab.services.K8sService
import com.rustyrazorblade.easydblab.services.KitConfig
import com.rustyrazorblade.easydblab.services.KitEndpointAddresses
import com.rustyrazorblade.easydblab.services.KitEndpointHost
import com.rustyrazorblade.easydblab.services.KitRuntime
import com.rustyrazorblade.easydblab.services.podSelector
import com.rustyrazorblade.easydblab.services.withKitName
import io.github.oshai.kotlinlogging.KotlinLogging
import org.koin.core.component.inject
import picocli.CommandLine.Command

private sealed interface KitRunningState {
    data class Running(
        val readyPods: Int,
        val totalPods: Int,
    ) : KitRunningState

    data object Stopped : KitRunningState

    data class Unknown(
        val reason: String,
    ) : KitRunningState
}

@RequiresProxy
@Command(name = "status")
class KitStatusCommand(
    private val kitName: String,
    private val installConfig: KitConfig,
) : PicoBaseCommand() {
    private val helmService: HelmService by inject()
    private val kubeService: K8sService by inject()
    private val endpointHost: KitEndpointHost by inject()

    override fun execute() {
        val state =
            if (installConfig.runtime != null) {
                checkRuntimeState(installConfig.runtime, kubeService)
            } else {
                checkFallbackState(kubeService)
            }

        when (state) {
            is KitRunningState.Running ->
                println("Status:    Running (${state.readyPods}/${state.totalPods} pods ready)")
            is KitRunningState.Stopped ->
                println("Status:    Stopped")
            is KitRunningState.Unknown ->
                println("Status:    Unknown (${state.reason})")
        }

        if (state is KitRunningState.Running) {
            printEndpoints()
        }
    }

    private fun checkRuntimeState(
        runtime: KitRuntime,
        kubeService: K8sService,
    ): KitRunningState {
        val namespace = runtime.namespace
        return when (runtime.type) {
            KitRuntime.RuntimeType.HELM -> {
                val release = runtime.release.ifBlank { kitName }
                // A failed lookup (no control node, helm failing) is Unknown with its cause, never Stopped; Ctrl-C stops status.
                val exists =
                    runCatchingInterruptibly { helmService.releaseExists(release = release, namespace = namespace) }.getOrElse { e ->
                        log.warn(e) { "Failed to look up helm release $release for kit $kitName" }
                        return KitRunningState.Unknown("helm query failed: ${e.messageOrString()}")
                    }
                if (!exists) return KitRunningState.Stopped
                val podSelector = withKitName(runtime.selector, kitName).ifBlank { "app.kubernetes.io/instance=$release" }
                stateOfPods(kubeService, podSelector, namespace) { pods ->
                    KitRunningState.Running(readyPods = countReadyPods(pods), totalPods = pods.size)
                }
            }
            KitRuntime.RuntimeType.DEPLOYMENT,
            KitRuntime.RuntimeType.STATEFULSET,
            KitRuntime.RuntimeType.PODS,
            -> stateOfPods(kubeService, podSelector(kitName, runtime), namespace, ::runningOrStopped)
        }
    }

    private fun checkFallbackState(kubeService: K8sService): KitRunningState =
        stateOfPods(kubeService, podSelector(kitName, runtime = null), KitRuntime.namespaceOf(null), ::runningOrStopped)

    /**
     * Lists the kit's pods and derives its state from them. A failed query is
     * [KitRunningState.Unknown] carrying the cause — never an empty list, which would
     * report a kit we could not see as stopped.
     */
    private fun stateOfPods(
        kubeService: K8sService,
        selector: String,
        namespace: String,
        fromPods: (List<KubernetesPod>) -> KitRunningState,
    ): KitRunningState =
        kubeService.listPodsByLabel(selector, namespace).fold(
            onSuccess = fromPods,
            onFailure = { e ->
                log.warn(e) { "Failed to list pods for kit $kitName ($selector in $namespace)" }
                KitRunningState.Unknown("K8s query failed: ${e.message}")
            },
        )

    private fun runningOrStopped(pods: List<KubernetesPod>): KitRunningState =
        if (pods.isEmpty()) {
            KitRunningState.Stopped
        } else {
            KitRunningState.Running(readyPods = countReadyPods(pods), totalPods = pods.size)
        }

    private fun countReadyPods(pods: List<KubernetesPod>): Int = pods.count { it.isReady() }

    /** Prints each endpoint where it is served, and a line with the reason for each one no pod serves. */
    private fun printEndpoints() {
        val report = KitEndpointAddresses.resolve(installConfig, kitName, clusterState.hosts, endpointHost)
        val lines = KitEndpointAddresses.formatLines(report)
        if (lines.isNotEmpty()) println(lines)
    }

    companion object {
        private val log = KotlinLogging.logger {}
    }
}
