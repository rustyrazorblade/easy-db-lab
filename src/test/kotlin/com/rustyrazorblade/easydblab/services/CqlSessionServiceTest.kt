package com.rustyrazorblade.easydblab.services

import com.datastax.oss.driver.api.core.CqlSession
import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.NetworkMode
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.driver.CqlSessionFactory
import com.rustyrazorblade.easydblab.kernel.ResourceManager
import com.rustyrazorblade.easydblab.proxy.SocksProxyService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class CqlSessionServiceTest : BaseKoinTest() {
    private lateinit var mockSocksProxy: SocksProxyService
    private lateinit var mockClusterStateManager: ClusterStateManager
    private lateinit var mockSessionFactory: CqlSessionFactory
    private lateinit var mockResourceManager: ResourceManager

    private val testHost =
        ClusterHost(
            publicIp = "54.1.2.3",
            privateIp = "10.0.1.5",
            alias = "db0",
            availabilityZone = "us-west-2a",
        )

    private fun stateWith(networkMode: NetworkMode) =
        ClusterState(
            name = "test",
            networkMode = networkMode,
            initConfig = InitConfig(target = AwsInitConfig()),
            target = TestProfiles.awsTarget(),
            hosts = mapOf(ServerType.Database to listOf(testHost)),
        )

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single<ClusterStateManager> { mockClusterStateManager }
                single<SocksProxyService> { mockSocksProxy }
                single<CqlSessionFactory> { mockSessionFactory }
                single<ResourceManager> { mockResourceManager }
            },
        )

    @BeforeEach
    fun setupMocks() {
        mockSocksProxy = mock()
        mockClusterStateManager = mock()
        mockSessionFactory = mock()
        mockResourceManager = mock()

        whenever(mockSocksProxy.getLocalPort()).thenReturn(1080)
        val mockSession = mock<CqlSession>()
        whenever(mockSession.isClosed).thenReturn(false)
        whenever(mockSessionFactory.createDirectSession(any(), any())).thenReturn(mockSession)
        whenever(mockSessionFactory.createSession(any(), any(), any())).thenReturn(mockSession)
    }

    @Test
    fun `does not start SOCKS proxy on a Tailscale cluster`() {
        whenever(mockClusterStateManager.load()).thenReturn(stateWith(networkMode = NetworkMode.Tailscale))

        val service =
            DefaultCqlSessionService(
                socksProxyService = mockSocksProxy,
                clusterStateManager = mockClusterStateManager,
                sessionFactory = mockSessionFactory,
                resourceManager = mockResourceManager,
            )

        service.execute("SELECT now() FROM system.local")

        verify(mockSocksProxy, never()).ensureRunning(any())
        verify(mockSessionFactory).createDirectSession(any(), any())
        verify(mockSessionFactory, never()).createSession(any(), any(), any())
    }

    @Test
    fun `connects directly with no SOCKS proxy in direct network mode`() {
        whenever(mockClusterStateManager.load()).thenReturn(stateWith(networkMode = NetworkMode.Direct))

        val service =
            DefaultCqlSessionService(
                socksProxyService = mockSocksProxy,
                clusterStateManager = mockClusterStateManager,
                sessionFactory = mockSessionFactory,
                resourceManager = mockResourceManager,
            )

        service.execute("SELECT now() FROM system.local")

        verify(mockSocksProxy, never()).ensureRunning(any())
        verify(mockSocksProxy, never()).getLocalPort()
        verify(mockSessionFactory).createDirectSession(any(), any())
        verify(mockSessionFactory, never()).createSession(any(), any(), any())
    }

    @Test
    fun `uses proxied session with port from SocksProxyService on a SOCKS cluster`() {
        whenever(mockClusterStateManager.load()).thenReturn(stateWith(networkMode = NetworkMode.Socks))

        val service =
            DefaultCqlSessionService(
                socksProxyService = mockSocksProxy,
                clusterStateManager = mockClusterStateManager,
                sessionFactory = mockSessionFactory,
                resourceManager = mockResourceManager,
            )

        service.execute("SELECT now() FROM system.local")

        verify(mockSocksProxy).getLocalPort()
        verify(mockSessionFactory).createSession(any(), any(), any())
        verify(mockSessionFactory, never()).createDirectSession(any(), any())
    }
}
