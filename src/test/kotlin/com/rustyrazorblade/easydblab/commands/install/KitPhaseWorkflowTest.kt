package com.rustyrazorblade.easydblab.commands.install

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.kubernetes.KubernetesPod
import com.rustyrazorblade.easydblab.services.KitMetrics
import com.rustyrazorblade.easydblab.services.kit.KitDirectory
import com.rustyrazorblade.easydblab.services.kit.KitPhaseRequest
import com.rustyrazorblade.easydblab.services.kit.KitPhaseWorkflow
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.koin.test.get
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.File
import java.time.Duration

/**
 * [KitPhaseWorkflow] called directly, with no picocli command, and the paths the command tests do
 * not pin: what a success does with and without a control node, the stop before an uninstall, and
 * the cluster state read only when a phase needs it.
 */
class KitPhaseWorkflowTest : KitRunnerCommandTestBase() {
    private val noControlState: ClusterState
        get() = clusterState.copy(hosts = clusterState.hosts.filterKeys { it != ServerType.Control })

    private fun run(
        kitName: String,
        phase: String,
        state: ClusterState = clusterState,
    ): Int =
        get<KitPhaseWorkflow>().run(
            KitPhaseRequest(
                kit = KitDirectory(kitName, File(workingDir, kitName)),
                requestedPhase = phase,
                stateSource = lazyOf(state),
                workspace = workingDir,
                backupName = "backup-test",
                runtimeArgs = emptyMap(),
            ),
        )

    private fun writeDashboard(kitName: String) {
        val dir = File(workingDir, "$kitName/dashboards").also { it.mkdirs() }
        File(dir, "overview.json").writeText("""{"uid": "mydb-overview", "title": "Overview", "panels": []}""")
    }

    @Test
    fun `aStartRunOutsidePicocliRecordsTheKitThenRegistersItsMetrics`() {
        writeKitYaml(
            "mydb",
            """
            name: mydb
            metrics:
              - type: scrape
                port: 9187
                job: pods
                pod-selector: "app=${'$'}{KIT_NAME}"
            start:
              - type: shell
                script: echo hello
            """.trimIndent(),
        )

        assertThat(run("mydb", "start")).isEqualTo(0)

        inOrder(mockClusterStateManager, mockKitHookExecutor) {
            verify(mockClusterStateManager).addRunningWorkload("mydb")
            verify(mockKitHookExecutor).firePostKitStart("mydb")
        }
        val targets = argumentCaptor<List<KitMetrics.Scrape>>()
        verify(mockMetricsRegistryService).register(any(), eq("mydb"), targets.capture())
        assertThat(targets.firstValue.single().podSelector).isEqualTo("app=mydb")
    }

    @Test
    fun `anUninstallOfARunningKitStopsItFirst`() {
        writeKitYaml(
            "mydb",
            """
            name: mydb
            stop:
              - type: shell
                script: echo stop
            uninstall:
              - type: shell
                script: echo uninstall
            """.trimIndent(),
        )
        clusterState.runningKits = setOf("mydb")

        assertThat(run("mydb", "uninstall")).isEqualTo(0)

        val phases = argumentCaptor<String>()
        verify(mockWorkloadStepExecutor, times(2)).execute(any(), phases.capture(), any())
        assertThat(phases.allValues).containsExactly("stop", "uninstall")
        verify(mockClusterStateManager).removeRunningWorkload("mydb")
        verify(mockMetricsRegistryService).deregister(any(), eq("mydb"))
        assertThat(File(workingDir, "mydb")).doesNotExist()
    }

    @Test
    fun `aStartWithNoControlNodeRecordsAndRegistersNothing`() {
        writeKitYaml(
            "mydb",
            """
            name: mydb
            metrics:
              - type: scrape
                port: 9187
            start:
              - type: shell
                script: echo hello
            """.trimIndent(),
        )
        writeDashboard("mydb")

        assertThat(run("mydb", "start", noControlState)).isEqualTo(0)

        verify(mockClusterStateManager, never()).addRunningWorkload(any())
        verify(mockKitHookExecutor, never()).firePostKitStart(any())
        verify(mockMetricsRegistryService, never()).register(any(), any(), any())
        verify(mockGrafanaClient, never()).installDashboard(any(), any(), any())
    }

    @Test
    fun `anUninstallWithNoControlNodeRemovesTheKitAndReleasesNothing`() {
        writeKitYaml(
            "mydb",
            """
            name: mydb
            uninstall:
              - type: shell
                script: echo uninstall
            """.trimIndent(),
        )
        val state = noControlState.also { it.runningKits = setOf("mydb") }

        assertThat(run("mydb", "uninstall", state)).isEqualTo(0)

        assertThat(File(workingDir, "mydb")).doesNotExist()
        verify(mockClusterStateManager, never()).removeRunningWorkload(any())
        verify(mockMetricsRegistryService, never()).deregister(any(), any())
    }

    @Test
    fun `anUninstallOfAStoppedKitWithNoUninstallPhaseRemovesItAndReleasesNothing`() {
        writeKitYaml(
            "mydb",
            """
            name: mydb
            start:
              - type: shell
                script: echo hello
            """.trimIndent(),
        )

        assertThat(run("mydb", "uninstall")).isEqualTo(0)

        assertThat(File(workingDir, "mydb")).doesNotExist()
        verify(mockClusterStateManager, never()).removeRunningWorkload(any())
        verify(mockMetricsRegistryService, never()).deregister(any(), any())
    }

    @Test
    fun `aFailedMetricsRegistrationStillReportsTheEndpoints`() {
        writeKitYaml(
            "mydb",
            """
            name: mydb
            metrics:
              - type: scrape
                port: 9187
            endpoints:
              - name: bolt
                node-type: db
                port: 30687
                type: native
            start:
              - type: shell
                script: echo hello
            """.trimIndent(),
        )
        whenever(mockMetricsRegistryService.register(any(), any(), any())).thenReturn(Result.failure(IllegalStateException("no")))

        var exitCode = 0
        val events = captureEvents { exitCode = run("mydb", "start") }

        assertThat(exitCode).isNotEqualTo(0)
        assertThat(events.filterIsInstance<Event.Kit.MetricsRegistrationFailed>()).hasSize(1)
        assertThat(
            events
                .filterIsInstance<Event.Kit.EndpointsAvailable>()
                .single()
                .endpoints
                .map { it.name },
        ).containsExactly("bolt")
    }

    @Test
    fun `aRefusedStartDoesNotReadTheClusterState`() {
        writeKitYaml(
            "mydb",
            """
            name: mydb
            collision-check: true
            runtime:
              type: pods
              selector: "easydblab/kit=mydb"
              namespace: db
            start:
              - type: shell
                script: echo start
            """.trimIndent(),
        )
        val runningPod =
            KubernetesPod(namespace = "db", name = "mydb-0", status = "Running", ready = "1/1", restarts = 0, age = Duration.ofMinutes(5))
        whenever(mockKubeService.listPodsByLabel("easydblab/kit=mydb", "db")).thenReturn(Result.success(listOf(runningPod)))
        whenever(mockClusterStateManager.load()).thenThrow(IllegalStateException("state.json must not be read"))

        var exitCode = 0
        val events = captureEvents { exitCode = command("mydb", "start").call() }

        assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
        assertThat(events.filterIsInstance<Event.Kit.CollisionDetected>()).hasSize(1)
    }
}
