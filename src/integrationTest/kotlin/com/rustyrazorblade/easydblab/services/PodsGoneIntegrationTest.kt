package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.SharedK3s
import io.fabric8.kubernetes.api.model.PodBuilder
import io.fabric8.kubernetes.client.KubernetesClient
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.time.Duration

/**
 * [KubernetesClient.awaitPodsGone] against a real K3s cluster: the wait counts only the pods its
 * selector matches in its own namespace. The same label in another namespace, and another label in
 * the same namespace, are left out of what it returns. A deleted pod ends the wait before its timeout.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PodsGoneIntegrationTest {
    private companion object {
        const val NAMESPACE = "pods-gone"
        const val OTHER_NAMESPACE = "pods-gone-other"
        const val LABEL = "easydblab/pods-gone"
        val TIMEOUT: Duration = Duration.ofSeconds(1)
        val INTERVAL: Duration = Duration.ofMillis(100)
        val GONE_TIMEOUT: Duration = Duration.ofSeconds(60)
    }

    private lateinit var client: KubernetesClient

    @BeforeAll
    fun setup() {
        SharedK3s.createNamespace(NAMESPACE)
        SharedK3s.createNamespace(OTHER_NAMESPACE)
        client = SharedK3s.client()
        create("x-here", NAMESPACE, "x")
        create("y-here", NAMESPACE, "y")
        create("x-there", OTHER_NAMESPACE, "x")
    }

    @AfterAll
    fun tearDown() {
        listOf(NAMESPACE, OTHER_NAMESPACE).forEach {
            client
                .pods()
                .inNamespace(it)
                .withGracePeriod(0)
                .delete()
        }
        client.close()
    }

    private fun create(
        name: String,
        namespace: String,
        value: String,
    ) {
        client
            .resource(
                PodBuilder()
                    .withNewMetadata()
                    .withName(name)
                    .withNamespace(namespace)
                    .addToLabels(LABEL, value)
                    .endMetadata()
                    .withNewSpec()
                    .withTerminationGracePeriodSeconds(0L)
                    .addNewContainer()
                    .withName("sleep")
                    .withImage(SharedK3s.BUSYBOX_IMAGE)
                    // Preloaded into K3s; never pulling makes a missing preload fail fast, not flake.
                    .withImagePullPolicy("Never")
                    .withCommand("sleep", "3600")
                    .endContainer()
                    .endSpec()
                    .build(),
            ).create()
    }

    @Test
    fun `the client entry point counts only the selector's pods in its namespace`() {
        val left = client.awaitPodsGone(NAMESPACE, "$LABEL=x", TIMEOUT, INTERVAL)

        assertThat(left.map { it.namespace to it.name }).containsExactly(NAMESPACE to "x-here")
    }

    @Test
    fun `a deleted pod ends the wait with nothing left before the timeout`() {
        create("z-here", NAMESPACE, "z")
        client
            .pods()
            .inNamespace(NAMESPACE)
            .withName("z-here")
            .withGracePeriod(0)
            .delete()
        val started = System.nanoTime()

        val left = client.awaitPodsGone(NAMESPACE, "$LABEL=z", GONE_TIMEOUT, INTERVAL)

        assertThat(left).isEmpty()
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(GONE_TIMEOUT)
    }
}
