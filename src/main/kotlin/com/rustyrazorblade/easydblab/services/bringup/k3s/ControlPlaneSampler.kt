package com.rustyrazorblade.easydblab.services.bringup.k3s

import com.rustyrazorblade.easydblab.common.PrometheusText
import com.rustyrazorblade.easydblab.common.messageOrString
import com.rustyrazorblade.easydblab.services.K8sClientProvider
import com.rustyrazorblade.easydblab.services.bringup.ControlPlaneHealth
import com.rustyrazorblade.easydblab.services.bringup.HealthSampler
import io.fabric8.kubernetes.api.model.ListOptionsBuilder
import io.fabric8.kubernetes.client.KubernetesClient
import io.fabric8.kubernetes.client.KubernetesClientException
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Takes one [ControlPlaneHealth.Sample] of the API server (design D8): how long a `get nodes` with
 * `limit=1` takes, which goes through the datastore like a full list without moving 1,000 Nodes,
 * and how much `apiserver_flowcontrol_rejected_requests_total`, summed over every priority level,
 * grew since the last sample. Both go through one client from [K8sClientProvider], on the
 * per-client SOCKS tunnel.
 *
 * Used from the health monitor's thread only: it keeps the last counter total.
 */
class ControlPlaneSampler private constructor(
    private val client: KubernetesClient,
) : HealthSampler,
    AutoCloseable {
    private var lastRejected: Double? = null

    /** One sample; a call that fails or that the API server refuses is [ControlPlaneHealth.Sample.Unreachable]. */
    override fun sample(): ControlPlaneHealth.Sample =
        try {
            val began = System.nanoTime()
            client.nodes().list(ListOptionsBuilder().withLimit(1L).build())
            val latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)
            val total = rejectedRequests(client.raw(METRICS_PATH).orEmpty())
            val growth = lastRejected?.let { (total - it).coerceAtLeast(0.0) } ?: 0.0
            lastRejected = total
            ControlPlaneHealth.Sample.Reading(latencyMs, growth.toLong())
        } catch (e: KubernetesClientException) {
            ControlPlaneHealth.Sample.Unreachable(e.messageOrString())
        } catch (e: IOException) {
            ControlPlaneHealth.Sample.Unreachable(e.messageOrString())
        }

    override fun close() = client.close()

    /** Opening a sampler, and reading the API server's metrics text. */
    companion object {
        private const val METRICS_PATH = "/metrics"
        private const val REJECTED = "apiserver_flowcontrol_rejected_requests_total"

        /** Opens a sampler on a client of its own from [clientProvider]; close it to stop. */
        fun open(clientProvider: K8sClientProvider): ControlPlaneSampler = ControlPlaneSampler(clientProvider.createClient())

        /**
         * The sum of every [REJECTED] series in the Prometheus text [metrics]; zero when the API
         * server has rejected nothing yet, since a counter series appears only once it counts. A
         * line whose value does not parse, or is infinite, adds nothing. A `NaN` value is kept, as
         * before, so it makes the sum `NaN`.
         */
        fun rejectedRequests(metrics: String): Double =
            PrometheusText
                .samples(metrics)
                .filter { it.name == REJECTED }
                .mapNotNull { sample -> sample.value?.takeUnless { it.isInfinite() } }
                .sum()
    }
}
