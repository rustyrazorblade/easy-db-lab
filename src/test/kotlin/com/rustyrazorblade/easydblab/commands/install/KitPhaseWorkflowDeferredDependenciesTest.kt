package com.rustyrazorblade.easydblab.commands.install

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.ClusterDatastore
import com.rustyrazorblade.easydblab.configuration.ClusterDatastores
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.proxy.ToolWrapperInstaller
import com.rustyrazorblade.easydblab.services.DefaultKitEndpointResolver
import com.rustyrazorblade.easydblab.services.KitEndpointResolver
import com.rustyrazorblade.easydblab.services.KitProcessEnvironment
import com.rustyrazorblade.easydblab.services.KitRefVars
import com.rustyrazorblade.easydblab.services.WorkloadStepExecutor
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.test.get
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.File

/**
 * A kit phase that neither starts nor stops the kit builds none of what only those need: the
 * workload probe, Grafana, the dashboard context (the object store), the metrics registry and the
 * kit hooks. None is bound here, so building one fails the phase. A script phase also builds no
 * step executor, which only typed steps use.
 */
class KitPhaseWorkflowDeferredDependenciesTest : BaseKoinTest() {
    private val stepExecutor: WorkloadStepExecutor = mock()
    private var stepExecutorsBuilt = 0

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                factory<WorkloadStepExecutor> {
                    stepExecutorsBuilt++
                    stepExecutor
                }
                single<KitEndpointResolver> { DefaultKitEndpointResolver(get()) }
                single<ClusterDatastores> {
                    ClusterDatastores { _, _ -> ClusterDatastore.Unavailable(reason = "not used here", remedy = "None") }
                }
                single { KitRefVars(get(), get(), get()) }
                single { KitProcessEnvironment(ToolWrapperInstaller()) }
            },
        )

    @BeforeEach
    fun setup() {
        whenever(stepExecutor.execute(any(), any(), any())).thenReturn(Result.success(Unit))
        get<ClusterStateManager>().replace(
            ClusterState(
                name = "test-cluster",
                initConfig = InitConfig(target = AwsInitConfig(), name = "test-cluster"),
                target = TestProfiles.awsTarget(),
                hosts =
                    mapOf(
                        ServerType.Control to
                            listOf(ClusterHost("54.1.2.3", "10.0.0.1", "control0", "us-west-2a", instanceId = "i-ctrl")),
                    ),
            ),
        )
    }

    private fun kitDir(): File {
        val workingDir = get<Context>().workingDirectory
        File(workingDir, Constants.K3s.LOCAL_KUBECONFIG).writeText("apiVersion: v1\nkind: Config\n")
        return File(workingDir, "mydb").also { it.mkdirs() }
    }

    @Test
    fun `aBackupPhaseBuildsNoStartOrStopDependency`() {
        val kitDir = kitDir()
        File(kitDir, Constants.Kit.CONFIG_FILE).writeText(
            """
            name: mydb
            runtime:
              type: pods
              selector: "easydblab/kit=mydb"
              namespace: db
            backup:
              - type: shell
                script: echo backup
            """.trimIndent(),
        )

        assertThat(KitRunnerCommand("mydb", kitDir, "backup").call()).isEqualTo(0)

        val phase = argumentCaptor<String>()
        verify(stepExecutor).execute(any(), phase.capture(), any())
        assertThat(phase.firstValue).isEqualTo("backup")
    }

    @Test
    fun `aScriptPhaseBuildsNoStepExecutor`() {
        val kitDir = kitDir()
        val script = File(kitDir, "bin/backup.sh").also { it.parentFile.mkdirs() }
        script.writeText("#!/bin/sh\nexit 0\n")
        assertThat(script.setExecutable(true)).isTrue()

        assertThat(KitRunnerCommand("mydb", kitDir, "backup").call()).isEqualTo(0)

        assertThat(stepExecutorsBuilt).isZero()
    }
}
