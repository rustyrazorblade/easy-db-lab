package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.kernel.retry.pollUntil
import com.rustyrazorblade.easydblab.kubernetes.KubernetesPod
import io.fabric8.kubernetes.client.KubernetesClient
import java.time.Duration
import java.time.Instant

// The one wait for "no pod under this selector is left in this namespace": awaitPodsGone. Its two
// entry points differ only in where the pods are listed from and in the bound the caller states:
// - KubernetesClient.awaitPodsGone: a deadline, over a client the caller already holds (the
//   teardown flush stops backends and the collector on one client).
// - K8sReadOperations.awaitPodsGone: a count of looks (a kit's stop wait, whose tests use a zero
//   interval, which a deadline cannot express).
// Both run the same poll: a failed list is looked at again until the bound, the last look's
// failure is rethrown, and the pods left at the last look are returned: empty means gone.

/**
 * Lists the pods [labelSelector] matches in [namespace] every [interval] until none is left or
 * [timeout] has passed, and returns the pods left at the last look (empty when they are gone). The
 * deadline alone bounds the wait, so a slow list cannot end it early.
 */
fun KubernetesClient.awaitPodsGone(
    namespace: String,
    labelSelector: String,
    timeout: Duration,
    interval: Duration,
): List<KubernetesPod> =
    awaitPodsGone(podsGoneName(namespace, labelSelector), interval, Int.MAX_VALUE, Instant.now().plus(timeout)) {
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
 * they are gone).
 */
fun K8sReadOperations.awaitPodsGone(
    namespace: String,
    labelSelector: String,
    maxLooks: Int,
    interval: Duration,
    counts: (KubernetesPod) -> Boolean = { true },
): List<KubernetesPod> =
    awaitPodsGone(podsGoneName(namespace, labelSelector), interval, maxLooks, deadline = null) {
        listPodsByLabel(labelSelector, namespace).getOrThrow().filter(counts)
    }

private fun podsGoneName(
    namespace: String,
    labelSelector: String,
) = "await-pods-gone-$namespace-$labelSelector"

/** The poll both entry points run, named [operationName]; [list] reads the pods that still count. */
private fun awaitPodsGone(
    operationName: String,
    interval: Duration,
    maxLooks: Int,
    deadline: Instant?,
    list: () -> List<KubernetesPod>,
): List<KubernetesPod> =
    pollUntil(
        operationName = operationName,
        maxAttempts = maxLooks,
        interval = interval,
        deadline = deadline,
        // A dropped API call over the tunnel during a minutes-long wait is looked at again.
        isTransient = { true },
        done = { it.isEmpty() },
        poll = list,
    )
