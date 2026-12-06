package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.DirectReadWait
import com.rustyrazorblade.easydblab.SharedK3s
import com.rustyrazorblade.easydblab.WorkspaceK8s
import io.fabric8.kubernetes.api.model.PodBuilder
import io.fabric8.kubernetes.client.KubernetesClient
import io.fabric8.kubernetes.client.readiness.Readiness
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.time.Duration
import java.util.stream.Stream

/**
 * Proves [DefaultK8sPodOperations.execInPod] against a real pod: each element of the command
 * reaches the container as exactly one argv word, in order, stdout is returned, and a non-zero exit
 * fails with the command's stderr.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PodExecIntegrationTest {
    companion object {
        private const val NAMESPACE = "pod-exec"
        private const val POD = "exec-target"
        private val READY_TIMEOUT: Duration = Duration.ofSeconds(120)

        /**
         * A command and the stdout it must print. `printf '[%s]'` brackets each argument it gets, so
         * an argument split or joined on the way to the container shows in the output.
         */
        @JvmStatic
        fun argvCases(): Stream<Arguments> =
            Stream.of(
                Arguments.of(listOf("echo", "hello"), "hello\n"),
                Arguments.of(listOf("printf", "[%s]", "a", "b", "c"), "[a][b][c]"),
                Arguments.of(listOf("printf", "[%s]", "two words", "x"), "[two words][x]"),
                Arguments.of(listOf("printf", "[%s]", "*", "\$HOME", "a;b"), "[*][\$HOME][a;b]"),
                Arguments.of(listOf("sh", "-c", "echo \"\$0-\$1\"", "first", "second"), "first-second\n"),
            )
    }

    private lateinit var client: KubernetesClient
    private lateinit var ops: DefaultK8sPodOperations

    @BeforeAll
    fun setup() {
        SharedK3s.createNamespace(NAMESPACE)
        client = SharedK3s.client()
        ops = DefaultK8sPodOperations(WorkspaceK8s.provider(SharedK3s.kubeConfigYaml()))
        client
            .pods()
            .inNamespace(NAMESPACE)
            .resource(
                PodBuilder()
                    .withNewMetadata()
                    .withName(POD)
                    .endMetadata()
                    .withNewSpec()
                    .addNewContainer()
                    .withName("main")
                    .withImage(SharedK3s.BUSYBOX_IMAGE)
                    // Preloaded into K3s; never pulling makes a missing preload fail fast, not flake.
                    .withImagePullPolicy("Never")
                    .withCommand("sh", "-c", "sleep 3600")
                    .endContainer()
                    .withTerminationGracePeriodSeconds(0)
                    .endSpec()
                    .build(),
            ).create()
        DirectReadWait.awaitPod(client, DirectReadWait.PodRef(NAMESPACE, POD), "is Ready", READY_TIMEOUT) {
            it != null && Readiness.isPodReady(it)
        }
    }

    @AfterAll
    fun tearDown() {
        // The namespace goes with its pod, so the shared cluster keeps nothing of this class.
        client.namespaces().withName(NAMESPACE).delete()
        client.close()
    }

    @ParameterizedTest
    @MethodSource("argvCases")
    fun `each command element reaches the container as one argument`(
        command: List<String>,
        expectedStdout: String,
    ) {
        assertThat(ops.execInPod(NAMESPACE, POD, command).getOrThrow()).isEqualTo(expectedStdout)
    }

    @Test
    fun `a non-zero exit fails with the command's stderr`() {
        val result = ops.execInPod(NAMESPACE, POD, listOf("sh", "-c", "echo broken >&2; exit 3"))

        assertThat(result.exceptionOrNull())
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("exit 3")
            .hasMessageContaining("broken")
    }
}
