package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import java.time.Duration

/**
 * The processes that send telemetry to the cluster's backends, as the pre-teardown save sees them.
 *
 * The OTel collector is the only client of Tempo's receiver: Beyla, the Java agents, the stress
 * sidecar, Fluent Bit and EMR all send to it. Stopping it quiets Tempo so its drain can finish, and
 * its graceful shutdown sends its last batches to Loki and Mimir while they still accept writes.
 * It is kept apart from [BackendWorkloads], whose contract covers only the backends.
 */
interface TelemetrySenders {
    /**
     * Deletes the collector's DaemonSet and waits up to [timeout] until its pods are gone. Succeeds
     * when the collector is already gone. [onDeleteAccepted] runs once the API has answered the
     * delete, before the wait, so a failure of the wait cannot be taken for a delete that never arrived.
     */
    fun stop(
        timeout: Duration,
        onDeleteAccepted: () -> Unit = {},
    )
}

/**
 * [TelemetrySenders] over the Kubernetes API.
 *
 * @property namespace where the collector's DaemonSet runs.
 * @property pollInterval how often the wait lists the collector's pods.
 */
class K8sTelemetrySenders(
    private val clientProvider: K8sClientProvider,
    private val namespace: String = Constants.K8s.NAMESPACE,
    private val pollInterval: Duration = Duration.ofSeconds(TeardownFlushConstants.POLL_INTERVAL_SECONDS),
) : TelemetrySenders {
    private companion object {
        const val COLLECTOR = Constants.K8s.OTEL_COLLECTOR_APP_LABEL
    }

    override fun stop(
        timeout: Duration,
        onDeleteAccepted: () -> Unit,
    ) = clientProvider.createClient().use { client ->
        client
            .apps()
            .daemonSets()
            .inNamespace(namespace)
            .withName(COLLECTOR)
            .delete()
        onDeleteAccepted()
        val left = client.awaitPodsGone(namespace, "${Constants.K8s.APP_NAME_LABEL}=$COLLECTOR", timeout, pollInterval)
        check(left.isEmpty()) {
            "$COLLECTOR still has ${left.size} pod(s) in $namespace ${timeout.seconds}s after its DaemonSet was deleted"
        }
    }
}
