package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import java.time.Duration

/**
 * How the pre-teardown flush stops the single-replica backends (Mimir, Loki). A backend is named by
 * its Deployment, which is also its pods' `app.kubernetes.io/name`.
 *
 * There is deliberately no way to scale a backend up or replace its pod: `down` never starts a
 * backend again (owner decision, 2026-09-26).
 */
interface BackendWorkloads {
    /** Scales [workload] to 0 and waits up to [timeout] until its pod is gone. */
    fun scaleDown(
        workload: String,
        timeout: Duration,
    )
}

/**
 * [BackendWorkloads] over the Kubernetes API.
 *
 * @property namespace where the backends' Deployments run.
 * @property pollInterval how often a wait lists the backend's pods.
 */
class K8sBackendWorkloads(
    private val clientProvider: K8sClientProvider,
    private val namespace: String = Constants.K8s.NAMESPACE,
    private val pollInterval: Duration = Duration.ofSeconds(TeardownFlushConstants.POLL_INTERVAL_SECONDS),
) : BackendWorkloads {
    override fun scaleDown(
        workload: String,
        timeout: Duration,
    ) = clientProvider.createClient().use { client ->
        client
            .apps()
            .deployments()
            .inNamespace(namespace)
            .withName(workload)
            .scale(0)
        val left = client.awaitPodsGone(namespace, "${Constants.K8s.APP_NAME_LABEL}=$workload", timeout, pollInterval)
        check(left.isEmpty()) { "$workload still has ${left.size} pod(s) in $namespace ${timeout.seconds}s after scale-down" }
    }
}
