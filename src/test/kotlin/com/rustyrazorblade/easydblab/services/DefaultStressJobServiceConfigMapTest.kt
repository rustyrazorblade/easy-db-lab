package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InfrastructureState
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.configuration.stress.StressJobConfig
import com.rustyrazorblade.easydblab.configuration.stress.StressSidecarConfig
import com.rustyrazorblade.easydblab.events.EventBus
import io.fabric8.kubernetes.api.model.batch.v1.Job
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Duration

/**
 * `startJob` creates the sidecar's ConfigMap before the Job: `DefaultStressJobService` makes the
 * cluster call, and [StressSidecarConfig] supplies the names and the rendered collector config. The
 * real config resource is rendered; only the cluster API is mocked.
 */
class DefaultStressJobServiceConfigMapTest : BaseKoinTest() {
    private val k8sService: K8sService = mock()

    private val controlHost =
        ClusterHost(publicIp = "54.1.2.3", privateIp = "10.0.1.5", alias = "control0", availabilityZone = "us-west-2a")

    private val config =
        StressJobConfig(
            jobName = "stress-cm",
            image = "ghcr.io/apache/cassandra-easy-stress:latest",
            contactPoints = "10.0.1.6",
            args = listOf("run", "KeyValue"),
        )

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single<ClusterStateManager> {
                    mock<ClusterStateManager>().also {
                        whenever(it.load()).thenReturn(
                            ClusterState(
                                name = "test-cluster",
                                infrastructure = InfrastructureState(vpcId = "vpc-test", region = "us-west-2"),
                                hosts = mapOf(ServerType.Control to listOf(controlHost)),
                            ),
                        )
                    }
                }
                single { TemplateService(get(), get()) }
            },
        )

    private fun service() =
        DefaultStressJobService(
            k8sService = k8sService,
            clusterStateManager = getKoin().get(),
            eventBus = EventBus(),
            templateService = getKoin().get(),
            podReadyPollInterval = Duration.ZERO,
        )

    @Test
    fun `creates the ConfigMap in the stress namespace, before the Job, holding the rendered config under the file name the Job runs`() {
        whenever(k8sService.createConfigMap(any(), any(), any(), any())).thenReturn(Result.success(Unit))
        whenever(k8sService.createJob(any(), any<Job>())).thenReturn(Result.failure(IllegalStateException("stop after the Job")))

        service().startJob(config)

        val data = argumentCaptor<Map<String, String>>()
        val order = inOrder(k8sService)
        order.verify(k8sService).createConfigMap(
            eq(Constants.Stress.NAMESPACE),
            eq(StressSidecarConfig.CONFIG_MAP_NAME),
            data.capture(),
            any(),
        )
        order.verify(k8sService).createJob(eq(Constants.Stress.NAMESPACE), any<Job>())
        assertThat(data.firstValue).containsOnlyKeys(StressSidecarConfig.FILE_NAME)
        assertThat(data.firstValue.getValue(StressSidecarConfig.FILE_NAME))
            .isEqualTo(StressSidecarConfig(getKoin().get()).render())
    }

    @Test
    fun `fails and creates no Job when the ConfigMap cannot be created`() {
        whenever(k8sService.createConfigMap(any(), any(), any(), any())).thenReturn(Result.failure(IllegalStateException("denied")))

        val result = service().startJob(config)

        assertThat(result.exceptionOrNull()).hasMessage("denied")
        verify(k8sService, never()).createJob(any(), any<Job>())
    }
}
