package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.kubernetes.KubernetesJob
import com.rustyrazorblade.easydblab.kubernetes.KubernetesNode
import com.rustyrazorblade.easydblab.kubernetes.KubernetesPod
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Duration

/**
 * [K8sReadOperations.awaitPodsGone] over a lister that answers from a script: it returns once no
 * counted pod is left, retries a failed list, fails with the last look's failure, makes exactly the
 * looks it is given, and ends on an interrupt with the flag set.
 */
class PodsGoneTest {
    /** Answers each list from [answers] in order, then repeats the last; records every selector and namespace asked. */
    private class ScriptedPods(
        private vararg val answers: () -> List<KubernetesPod>,
    ) : K8sReadOperations {
        val asked = mutableListOf<Pair<String, String>>()

        override fun listPodsByLabel(
            labelSelector: String,
            namespace: String,
        ): Result<List<KubernetesPod>> {
            asked += labelSelector to namespace
            return runCatching { answers[minOf(asked.size, answers.size) - 1]() }
        }

        override fun listJobs(namespace: String?): Result<List<KubernetesJob>> = error("not used")

        override fun listPods(namespace: String?): Result<List<KubernetesPod>> = error("not used")

        override fun getNodes(): Result<List<KubernetesNode>> = error("not used")

        override fun isReachable(): Result<Boolean> = error("not used")
    }

    private fun pod(
        name: String,
        phase: String = "Running",
    ) = KubernetesPod(namespace = "ns", name = name, status = phase, ready = "0/1", restarts = 0, age = Duration.ZERO)

    private fun ScriptedPods.await(
        maxLooks: Int = 10,
        counts: (KubernetesPod) -> Boolean = { true },
    ) = awaitPodsGone("ns", "app=x", maxLooks, Duration.ZERO, counts)

    @Test
    fun `returns once no counted pod is left`() {
        val pods = ScriptedPods({ listOf(pod("a")) }, { listOf(pod("a")) }, { emptyList() })

        val left = pods.await()

        assertThat(left).isEmpty()
        assertThat(pods.asked).hasSize(3).allMatch { it == ("app=x" to "ns") }
    }

    @Test
    fun `a finished pod does not count`() {
        val pods = ScriptedPods({ listOf(pod("done", phase = "Succeeded")) })

        val left = pods.await(counts = { it.status != "Succeeded" })

        assertThat(left).isEmpty()
        assertThat(pods.asked).hasSize(1)
    }

    @Test
    fun `a failed list is retried`() {
        val pods = ScriptedPods({ error("connection reset") }, { emptyList() })

        assertThat(pods.await()).isEmpty()
        assertThat(pods.asked).hasSize(2)
    }

    @Test
    fun `the last look's failure fails the wait`() {
        val pods = ScriptedPods({ error("connection reset") })

        assertThatThrownBy { pods.await(maxLooks = 3) }.isInstanceOf(IllegalStateException::class.java).hasMessage("connection reset")
        assertThat(pods.asked).hasSize(3)
    }

    @Test
    fun `makes exactly maxLooks looks with a zero interval and returns what is left`() {
        val pods = ScriptedPods({ listOf(pod("a")) })

        val left = pods.await(maxLooks = 4)

        assertThat(left.map { it.name }).containsExactly("a")
        assertThat(pods.asked).hasSize(4)
    }

    /** The look itself sets the flag, as a thread interrupted mid-list would be, so the wait after it is cut. */
    @Test
    fun `an interrupt during the wait is an InterruptedException with the flag set`() {
        val pods =
            ScriptedPods({
                Thread.currentThread().interrupt()
                listOf(pod("a"))
            })
        try {
            assertThatThrownBy {
                pods.awaitPodsGone("ns", "app=x", maxLooks = 5, interval = Duration.ofSeconds(10))
            }.isInstanceOf(InterruptedException::class.java)
            assertThat(Thread.currentThread().isInterrupted).isTrue()
            assertThat(pods.asked).hasSize(1)
        } finally {
            Thread.interrupted()
        }
    }
}
