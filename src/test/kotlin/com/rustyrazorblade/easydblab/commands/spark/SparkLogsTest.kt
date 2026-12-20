package com.rustyrazorblade.easydblab.commands.spark

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestModules
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.SparkClusterInfo
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.services.FakeLokiQueryService
import com.rustyrazorblade.easydblab.services.LokiQueryService
import com.rustyrazorblade.easydblab.services.SparkJobState
import com.rustyrazorblade.easydblab.services.SparkService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.time.Instant

class SparkLogsTest : BaseKoinTest() {
    private lateinit var mockSparkService: SparkService
    private val loki = FakeLokiQueryService()
    private val stdout = ByteArrayOutputStream()
    private val originalOut = System.out

    private val testClusterInfo =
        SparkClusterInfo(
            clusterId = "j-TESTCLUSTER",
            name = "test-emr",
            masterPublicDns = "ec2-1-2-3-4.compute-1.amazonaws.com",
            state = "WAITING",
        )

    override fun additionalTestModules(): List<Module> =
        listOf(
            TestModules.fixedTimeModule(),
            module {
                single<SparkService> { mockSparkService }
                single<ClusterStateManager> {
                    mock<ClusterStateManager>().also {
                        whenever(it.load()).thenReturn(ClusterState(name = "test-cluster", clusterId = "c1"))
                    }
                }
                single<LokiQueryService> { loki }
            },
        )

    @BeforeEach
    fun setupMocks() {
        mockSparkService = mock()
        System.setOut(PrintStream(stdout))

        whenever(mockSparkService.validateCluster()).thenReturn(Result.success(testClusterInfo))
        whenever(mockSparkService.getStepDetails(any(), any()))
            .thenReturn(Result.success(stepDetails("s-TEST", name = "named-job")))
    }

    private fun stepDetails(
        stepId: String,
        name: String,
    ) = SparkService.StepDetails(
        stepId = stepId,
        name = name,
        state = SparkJobState.COMPLETED,
        stateChangeReasonCode = null,
        stateChangeReasonMessage = null,
        failureReason = null,
        failureMessage = null,
        failureLogFile = null,
        creationTime = null,
        startTime = null,
        endTime = null,
        jarPath = null,
        mainClass = null,
        args = emptyList(),
    )

    @AfterEach
    fun restoreStdout() {
        System.setOut(originalOut)
        stdout.reset()
    }

    @Nested
    inner class Validation {
        @Test
        fun `execute fails when cluster validation fails`() {
            whenever(mockSparkService.validateCluster())
                .thenReturn(Result.failure(RuntimeException("No EMR cluster found")))

            val command = SparkLogs()

            assertThatThrownBy { command.execute() }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("No EMR cluster found")
        }

        @Test
        fun `execute fails when no jobs found`() {
            whenever(mockSparkService.listJobs(eq("j-TESTCLUSTER"), any()))
                .thenReturn(Result.success(emptyList()))

            val command = SparkLogs()

            assertThatThrownBy { command.execute() }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("No jobs found")
        }
    }

    @Nested
    inner class SuccessfulQuery {
        @Test
        fun `execute queries the logs of the provided step's job`() {
            whenever(mockSparkService.getStepDetails(eq("j-TESTCLUSTER"), eq("s-TESTSTEP")))
                .thenReturn(Result.success(stepDetails("s-TESTSTEP", name = "BulkWriter")))
            loki.result = Result.success(listOf("log line 1"))

            val command = SparkLogs()
            command.stepId = "s-TESTSTEP"
            command.execute()

            val call = loki.calls.single()
            assertThat(call.logql).isEqualTo("""{cluster="test-cluster-c1", service_name="spark-BulkWriter"}""")
            assertThat(call.limit).isEqualTo(100)
        }

        @Test
        fun `execute queries the most recent job's logs when no step is given`() {
            val job =
                SparkService.JobInfo(
                    stepId = "s-RECENT",
                    name = "recent-job",
                    state = SparkJobState.COMPLETED,
                    startTime = Instant.now(),
                )
            whenever(mockSparkService.listJobs(eq("j-TESTCLUSTER"), eq(1)))
                .thenReturn(Result.success(listOf(job)))
            loki.result = Result.success(listOf("log line"))

            SparkLogs().execute()

            assertThat(loki.calls.single().logql).isEqualTo("""{cluster="test-cluster-c1", service_name="spark-recent-job"}""")
        }

        @Test
        fun `execute displays log entries`() {
            loki.result = Result.success(listOf("2024-01-01 Step started", "2024-01-01 Step completed"))

            val command = SparkLogs()
            command.stepId = "s-TEST"
            command.execute()

            val output = stdout.toString()
            assertThat(output).contains("Step started")
            assertThat(output).contains("Found 2 log entries")
        }

        @Test
        fun `execute shows no logs message with tips and succeeds`() {
            val command = SparkLogs()
            command.stepId = "s-TEST"
            command.execute()

            val output = stdout.toString()
            assertThat(output).contains("No logs found")
            assertThat(output).contains("Tips")
        }

        @Test
        fun `execute uses custom limit and time range`() {
            val command = SparkLogs()
            command.stepId = "s-TEST"
            command.window.since = "30m"
            command.limit = 500
            command.execute()

            val call = loki.calls.single()
            assertThat(call.limit).isEqualTo(500)
            assertThat(call.window).isEqualTo(TimeWindow(NOW.minusSeconds(1800), NOW))
        }

        @Test
        fun `the window defaults to the last day`() {
            val command = SparkLogs()
            command.stepId = "s-TEST"
            command.execute()

            assertThat(loki.calls.single().window).isEqualTo(TimeWindow(NOW.minusSeconds(86400), NOW))
        }

        @Test
        fun `start and end reach Loki as the window`() {
            val command = SparkLogs()
            command.stepId = "s-TEST"
            command.window.start = "-3h"
            command.window.end = "-2h"
            command.execute()

            assertThat(loki.calls.single().window).isEqualTo(TimeWindow(NOW.minusSeconds(10800), NOW.minusSeconds(7200)))
        }

        @Test
        fun `since with start is printed, fails the command, and nothing is queried`() {
            val command = SparkLogs()
            command.stepId = "s-TEST"
            command.window.since = "1h"
            command.window.start = "-2h"

            assertThatThrownBy { command.execute() }.isInstanceOf(CommandFailedException::class.java)
            assertThat(stdout.toString()).contains("--since cannot be combined with --start")
            assertThat(loki.calls).isEmpty()
        }

        @Test
        fun `the step and the window are printed as text before the logs`() {
            loki.result = Result.success(listOf("log line 1"))

            val command = SparkLogs()
            command.stepId = "s-TEST"
            command.execute()

            assertThat(stdout.toString()).startsWith(
                "Querying logs for step: s-TEST\nWindow: 2026-12-18T10:00:00-08:00 to 2026-12-19T10:00:00-08:00, limit 100\n",
            )
        }
    }

    @Nested
    inner class ErrorHandling {
        @Test
        fun `execute fails when the given step cannot be found`() {
            whenever(mockSparkService.getStepDetails(eq("j-TESTCLUSTER"), eq("s-MISSING")))
                .thenReturn(Result.failure(RuntimeException("Step s-MISSING does not exist")))

            val command = SparkLogs()
            command.stepId = "s-MISSING"

            assertThatThrownBy { command.execute() }
                .isInstanceOf(IllegalStateException::class.java)
                .hasMessageContaining("s-MISSING does not exist")
        }

        @Test
        fun `a Loki failure fails the command with the reason and tips`() {
            loki.result = Result.failure(RuntimeException("Connection refused"))

            val command = SparkLogs()
            command.stepId = "s-TEST"

            assertThatThrownBy { command.execute() }
                .isInstanceOf(CommandFailedException::class.java)
                .hasMessageContaining("Connection refused")

            // The failure reporter prints nothing for a CommandFailedException, so the command must.
            assertThat(stdout.toString()).contains("Failed to query logs: Connection refused", "Tips")
        }
    }

    private companion object {
        /** The fixed clock's now, from [TestModules.fixedTimeModule]. */
        val NOW: Instant = Instant.parse("2026-12-19T18:00:00Z")
    }
}
