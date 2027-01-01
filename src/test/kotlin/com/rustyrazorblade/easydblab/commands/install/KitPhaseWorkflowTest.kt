package com.rustyrazorblade.easydblab.commands.install

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TelemetryRedirect
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.kubernetes.KubernetesPod
import com.rustyrazorblade.easydblab.services.KitMetrics
import com.rustyrazorblade.easydblab.services.kit.KitDirectory
import com.rustyrazorblade.easydblab.services.kit.KitPhaseRequest
import com.rustyrazorblade.easydblab.services.kit.KitPhaseWorkflow
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.catchThrowable
import org.assertj.core.api.Assumptions.assumeThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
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
import java.io.IOException
import java.time.Duration

/**
 * [KitPhaseWorkflow] called directly, with no picocli command, and the paths the command tests do
 * not pin: what a success does with and without a control node, the stop before an uninstall, the
 * cluster state read only when a phase needs it, and the failures each phase service handles on
 * its own.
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
        inOrder(mockClusterStateManager, mockKitHookExecutor) {
            verify(mockClusterStateManager).removeRunningWorkload("mydb")
            verify(mockKitHookExecutor).firePostKitStop("mydb")
        }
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

    @Test
    fun `aTargetWhoseKitYamlCannotBeReadFailsThePhaseBeforeItsScriptRuns`() {
        File(File(workingDir, "clickhouse").also { it.mkdirs() }, Constants.Kit.CONFIG_FILE).writeText("name: clickhouse\nendpoints: [\n")
        writeKitYaml(
            "bench",
            """
            name: bench
            args:
              - flag: --target
                variable: TARGET
                type: kit-ref
            """.trimIndent(),
        )
        writeResolvedArgs("bench", mapOf("TARGET" to "clickhouse"))
        val ran = File(workingDir, "ran.txt")
        writeScript("bench", "start", "touch \"${ran.absolutePath}\"")

        var exitCode = 0
        val events = captureEvents { exitCode = run("bench", "start") }

        assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
        assertThat(ran).doesNotExist()
        val unusable = events.filterIsInstance<Event.Kit.TargetUnusable>().single()
        assertThat(unusable.phase).isEqualTo("start")
        assertThat(unusable.reason)
            .startsWith("Target kit 'clickhouse': cannot read ")
            .contains(File(workingDir, "clickhouse/${Constants.Kit.CONFIG_FILE}").path)
    }

    @Test
    fun `aStartOnATelemetryRedirectClusterInstallsNoDashboard`() {
        writeKitYaml(
            "mydb",
            """
            name: mydb
            start:
              - type: shell
                script: echo hello
            """.trimIndent(),
        )
        writeDashboard("mydb")
        val redirected =
            clusterState.copy(
                initConfig = clusterState.initConfig?.copy(telemetryRedirect = TelemetryRedirect(metrics = "http://obs.example.com:9009")),
            )

        assertThat(run("mydb", "start", redirected)).isEqualTo(0)

        verify(mockGrafanaClient, never()).installDashboard(any(), any(), any())
    }

    /** As on main, a failed directory delete after the uninstall phase ends the run before the kit is released. */
    @Test
    fun `aKitDirectoryThatCannotBeRemovedAfterItsUninstallPhaseFailsTheRunBeforeReleasingTheKit`() {
        // Root deletes a file in a read-only directory, so the delete would not fail.
        assumeThat(System.getProperty("user.name")).isNotEqualTo("root")
        writeKitYaml(
            "mydb",
            """
            name: mydb
            uninstall:
              - type: shell
                script: echo uninstall
            """.trimIndent(),
        )
        clusterState.runningKits = setOf("mydb")
        val locked = File(workingDir, "mydb/locked").apply { mkdirs() }
        File(locked, "f").writeText("x")
        assertThat(locked.setWritable(false)).isTrue()
        try {
            val thrown = catchThrowable { run("mydb", "uninstall") }

            assertThat(thrown).isInstanceOf(IOException::class.java)
            verify(mockWorkloadStepExecutor).execute(any(), eq("uninstall"), any())
            verify(mockClusterStateManager, never()).removeRunningWorkload(any())
            verify(mockMetricsRegistryService, never()).deregister(any(), any())
        } finally {
            locked.setWritable(true)
        }
    }

    @Test
    fun `aPhaseTheKitDoesNotDeclareFailsWithoutRunningAnyStep`() {
        writeKitYaml(
            "mydb",
            """
            name: mydb
            start:
              - type: shell
                script: echo hello
            """.trimIndent(),
        )

        assertThatThrownBy { run("mydb", "backup") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("No typed phase or script found for 'backup' in kit 'mydb'")
        verify(mockWorkloadStepExecutor, never()).execute(any(), any(), any())
    }

    @Test
    fun `aStartWhoseEndpointLookupThrowsStillSucceedsAndReportsNoEndpoints`() {
        writeKitYaml(
            "mydb",
            """
            name: mydb
            endpoints:
              - name: ui
                node-type: db
                port: 8080
                type: http
                pod-selector: app=mydb
            start:
              - type: shell
                script: echo hello
            """.trimIndent(),
        )
        whenever(mockKubeService.listPodsByLabel(any(), any())).thenThrow(IllegalStateException("cluster API down"))

        var exitCode = -1
        val events = captureEvents { exitCode = run("mydb", "start") }

        assertThat(exitCode).isEqualTo(0)
        assertThat(events.filterIsInstance<Event.Kit.EndpointsAvailable>()).isEmpty()
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["stop", "uninstall"])
    fun `aFailedMetricsDeregistrationStillReleasesTheKit`(phase: String) {
        writeKitYaml(
            "mydb",
            """
            name: mydb
            $phase:
              - type: shell
                script: echo $phase
            """.trimIndent(),
        )
        clusterState.runningKits = setOf("mydb")
        whenever(mockMetricsRegistryService.deregister(any(), any())).thenReturn(Result.failure(IllegalStateException("no")))

        assertThat(run("mydb", phase)).isEqualTo(0)

        verify(mockClusterStateManager).removeRunningWorkload("mydb")
    }

    @Test
    fun `aRejectedDashboardFailsTheStartButStillReportsTheEndpoints`() {
        writeKitYaml(
            "mydb",
            """
            name: mydb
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
        writeDashboard("mydb")
        whenever(mockGrafanaClient.installDashboard(any(), any(), any())).thenReturn(Result.failure(IllegalStateException("rejected")))

        var exitCode = 0
        val events = captureEvents { exitCode = run("mydb", "start") }

        assertThat(exitCode).isEqualTo(Constants.ExitCodes.ERROR)
        assertThat(events.filterIsInstance<Event.Grafana.KitDashboardInstallFailed>()).hasSize(1)
        assertThat(
            events
                .filterIsInstance<Event.Kit.EndpointsAvailable>()
                .single()
                .endpoints
                .map { it.name },
        ).containsExactly("bolt")
    }
}
