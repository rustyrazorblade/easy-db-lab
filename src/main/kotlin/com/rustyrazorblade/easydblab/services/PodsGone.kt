package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.kernel.retry.pollUntil
import com.rustyrazorblade.easydblab.kernel.retry.pollUntilWithin
import com.rustyrazorblade.easydblab.kubernetes.KubernetesPod
import io.fabric8.kubernetes.client.KubernetesClient
import java.time.Duration

// The one wait for "no pod under this selector is left in this namespace". There are two entry
// points, one per bound; a caller picks the one its bound is stated in:
// - KubernetesClient.awaitPodsGone: a timeout, over a client the caller already holds (the
//   teardown flush stops backends and the collector on one client).
// - K8sReadOperations.awaitPodsGone: a count of looks (a kit's stop wait, whose tests use a zero
//   interval, which a timeout cannot express).
// Both retry a failed list until the bound, rethrow the last look's failure, and return the pods
// left at the last look: empty means gone.

/**
 * Lists the pods [labelSelector] matches in [namespace] every [interval] until none is left or
 * [timeout] has passed, and returns the pods left at the last look (empty when they are gone). A
 * failed list is retried; the last look's failure is rethrown.
 */
fun KubernetesClient.awaitPodsGone(
    namespace: String,
    labelSelector: String,
    timeout: Duration,
    interval: Duration,
): List<KubernetesPod> =
    pollUntilWithin(
        operationName = podsGoneName(namespace, labelSelector),
        timeout = timeout,
        interval = interval,
        // A dropped API call over the tunnel during a minutes-long wait is looked at again.
        isTransient = { true },
        done = ::gone,
    ) {
        pods()
            .inNamespace(namespace)
            .withLabelSelector(labelSelector)
            .list()
            .items
            .map { it.toKubernetesPod() }
    }

/**
 * Lists the pods [labelSelector] matches in [namespace] up to [maxLooks] times, [interval] apart,
 * until none that [counts] is left, and returns the counted pods left at the last look (empty when
 * they are gone). A failed list is retried; the last look's failure is rethrown.
 */
fun K8sReadOperations.awaitPodsGone(
    namespace: String,
    labelSelector: String,
    maxLooks: Int,
    interval: Duration,
    counts: (KubernetesPod) -> Boolean = { true },
): List<KubernetesPod> =
    pollUntil(
        operationName = podsGoneName(namespace, labelSelector),
        maxAttempts = maxLooks,
        interval = interval,
        // A dropped API call over the tunnel during a minutes-long wait is looked at again.
        isTransient = { true },
        done = ::gone,
    ) { listPodsByLabel(labelSelector, namespace).getOrThrow().filter(counts) }

private fun podsGoneName(
    namespace: String,
    labelSelector: String,
) = "await-pods-gone-$namespace-$labelSelector"

private fun gone(pods: List<KubernetesPod>): Boolean = pods.isEmpty()
