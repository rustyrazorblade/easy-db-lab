package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.RecordingEventListener
import com.rustyrazorblade.easydblab.events.eks.Eks
import com.rustyrazorblade.easydblab.providers.aws.AwsTimeoutException
import com.rustyrazorblade.easydblab.providers.aws.eks.EksStatus
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import software.amazon.awssdk.services.eks.model.EksException
import java.time.Duration

/**
 * The EKS waits: a failed state ends the wait on the describe that sees it, with the health
 * issues; a state that never settles reaches the timeout on the poll clock; a transient describe
 * failure is looked at again and any other ends the wait.
 */
class EksWaitsTest {
    private val api = RecordingEksApi()
    private val clock = LookClock(Duration.ofSeconds(15)).also { api.onDescribe = it::look }
    private val eventBus = EventBus()
    private val events = RecordingEventListener().also(eventBus::addListener)
    private val waits = EksWaits(api, eventBus, clock, Duration.ZERO)

    /** One wait and the state that fails it. */
    class FailedCase(
        val name: String,
        val arrange: (RecordingEksApi) -> Unit,
        val wait: (EksWaits) -> Any?,
    ) {
        override fun toString(): String = name
    }

    companion object {
        private const val ISSUE = "NodeCreationFailure: instances failed to join the cluster"

        /** The looks a 30-minute wait makes at one look per 15 seconds: at 0 seconds and at each 15 seconds up to 30 minutes. */
        private const val TIMEOUT_LOOKS = 121

        /** More transient failures than the wait has looks, so every look fails. */
        private const val TRANSIENT_LOOKS = TIMEOUT_LOOKS + 10

        @JvmStatic
        fun failedStates(): List<Arguments> =
            listOf(
                FailedCase("cluster FAILED", { it.cluster.rescript(listOf(EksStatus.FAILED)) }) { it.clusterActive("c") },
                FailedCase(
                    "node group CREATE_FAILED",
                    { it.nodegroup.rescript(listOf(EksStatus.CREATE_FAILED)) },
                ) { it.nodegroupActive("c", "n") },
                FailedCase("node group DEGRADED", { it.nodegroup.rescript(listOf(EksStatus.DEGRADED)) }) { it.nodegroupActive("c", "n") },
                FailedCase(
                    "node group DELETE_FAILED while waiting for it to go",
                    { it.nodegroup.rescript(listOf(EksStatus.DELETE_FAILED)) },
                ) {
                    it.nodegroupGone("c", "n")
                },
                FailedCase("update Failed", { it.update.rescript(listOf(EksStatus.UPDATE_FAILED)) }) { it.updateSuccessful("c", "u") },
                FailedCase(
                    "update Cancelled",
                    { it.update.rescript(listOf(EksStatus.UPDATE_CANCELLED)) },
                ) { it.updateSuccessful("c", "u") },
            ).map { Arguments.of(it) }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("failedStates")
    fun `a failed state ends the wait on the first describe with the health issues`(case: FailedCase) {
        case.arrange(api)
        api.clusterIssues = listOf(ISSUE)
        api.nodegroupIssues = listOf(ISSUE)
        api.updateErrors = listOf(ISSUE)

        assertThatThrownBy { case.wait(waits) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(ISSUE)
        assertThat(api.log).hasSize(1)
    }

    @Test
    fun `a cluster that stays creating reaches the timeout on the poll clock`() {
        api.cluster.rescript(listOf(EksStatus.CREATING))

        assertThatThrownBy { waits.clusterActive("c") }
            .isInstanceOf(AwsTimeoutException::class.java)
            .hasMessageContaining("30 minutes")
        assertThat(clock.elapsed).isEqualTo(Duration.ofMinutes(30))
    }

    @Test
    fun `a transient describe failure is looked at again`() {
        api.cluster.rescript(listOf(EksStatus.ACTIVE))
        api.failNext(
            "DescribeCluster",
            EksException
                .builder()
                .message("slow down")
                .statusCode(503)
                .build(),
        )

        val view = waits.clusterActive("c")

        assertThat(view.status).isEqualTo(EksStatus.ACTIVE)
        assertThat(api.count("DescribeCluster")).isEqualTo(2)
    }

    @Test
    fun `transient describe failures that never stop reach the timeout, not the failure`() {
        api.cluster.rescript(listOf(EksStatus.ACTIVE))
        repeat(TRANSIENT_LOOKS) {
            api.failNext(
                "DescribeCluster",
                EksException
                    .builder()
                    .message("slow down")
                    .statusCode(503)
                    .build(),
            )
        }

        assertThatThrownBy { waits.clusterActive("c") }
            .isInstanceOf(AwsTimeoutException::class.java)
            .hasMessageContaining("30 minutes")
        assertThat(api.count("DescribeCluster")).isEqualTo(TIMEOUT_LOOKS)
        assertThat(events.events.filterIsInstance<Eks.WaitProgress>().map { it.state }).allMatch { it.startsWith("unreachable") }
    }

    @Test
    fun `any other describe failure ends the wait with its own exception`() {
        api.failNext(
            "DescribeCluster",
            EksException
                .builder()
                .message("access denied")
                .statusCode(403)
                .build(),
        )

        assertThatThrownBy { waits.clusterActive("c") }.isInstanceOf(EksException::class.java).hasMessageContaining("access denied")
    }

    @Test
    fun `each look reports the state and the time waited`() {
        api.cluster.rescript(listOf(EksStatus.CREATING, EksStatus.ACTIVE))

        waits.clusterActive("c")

        assertThat(events.events.filterIsInstance<Eks.WaitProgress>().map { it.state to it.elapsedSeconds })
            .containsExactly(EksStatus.CREATING to 0L, EksStatus.ACTIVE to 15L)
    }

    @Test
    fun `waiting for a cluster to go ends when a describe finds nothing`() {
        api.cluster.rescript(RecordingEksApi.deleting(3))

        waits.clusterGone("c")

        assertThat(api.count("DescribeCluster")).isEqualTo(4)
    }
}
