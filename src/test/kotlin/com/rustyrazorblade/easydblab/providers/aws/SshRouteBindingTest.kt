package com.rustyrazorblade.easydblab.providers.aws

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.Host
import com.rustyrazorblade.easydblab.configuration.SshTransport
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.aws.withAws
import com.rustyrazorblade.easydblab.providers.aws.ssm.RegionalSsmRoutes
import com.rustyrazorblade.easydblab.providers.aws.ssm.SsmProxyWrapper
import com.rustyrazorblade.easydblab.providers.ssh.RegionRemote
import com.rustyrazorblade.easydblab.providers.ssh.RegionalRemoteOperations
import com.rustyrazorblade.easydblab.providers.ssh.SSHConnectionProvider
import com.rustyrazorblade.easydblab.providers.ssh.SshEndpoint
import com.rustyrazorblade.easydblab.providers.ssh.SshRoute
import com.rustyrazorblade.easydblab.providers.ssh.sshModule
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.mockito.kotlin.mock
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import java.io.File
import java.time.Duration

/**
 * Tests that [awsClientsModule] binds the [SshRoute] the profile's SSH transport selects, with the
 * generic [sshModule] taking it. That binding is the one place the transport is decided, so a wrong branch
 * there would send every SSH connection down the wrong path.
 */
internal class SshRouteBindingTest : BaseKoinTest() {
    override fun additionalTestModules(): List<Module> =
        listOf(
            awsClientsModule,
            sshModule,
            module {
                single<AwsCredentialsProvider> {
                    StaticCredentialsProvider.create(AwsBasicCredentials.create("AKIATEST", "test-secret"))
                }
            },
        )

    private val host =
        Host(public = "54.1.2.3", private = "10.0.0.7", alias = "db0", availabilityZone = "us-west-2a", instanceId = "i-0abc")

    @Test
    fun `the ssm transport binds the Session Manager route`() {
        useTransport(SshTransport.Ssm)

        getKoin().get<SshRoute>().use { route ->
            assertThat(route.proxyCommand(host)).contains("AWS-StartSSHSession", "--target i-0abc", "--region us-west-2")
            assertThat(route.tunnelVerifyAttempts).isEqualTo(Constants.Proxy.SSM_TUNNEL_VERIFY_ATTEMPTS)
            assertThat(route.authTimeout).isEqualTo(Duration.ofSeconds(30))
            // The ProxyCommand runs through the packaged wrapper, installed into the profile dir.
            val wrapper = File(getKoin().get<Context>().profileDir, SsmProxyWrapper.FILE_NAME)
            assertThat(route.proxyCommand(host)).contains(" ${wrapper.absolutePath} aws ssm start-session")
            assertThat(wrapper).isFile()
            assertThat(wrapper.canExecute()).isTrue()
        }
    }

    @Test
    fun `the direct transport binds the public-IP route`() {
        useTransport(SshTransport.Direct)

        val route = getKoin().get<SshRoute>()

        assertThat(route.proxyCommand(host)).isNull()
        assertThat(route.endpoint(host)).isEqualTo(SshEndpoint("54.1.2.3", 22))
        assertThat(route.tunnelVerifyAttempts).isEqualTo(Constants.Proxy.DIRECT_TUNNEL_VERIFY_ATTEMPTS)
        // null keeps MINA's own authentication timeout (120s) for direct connections.
        assertThat(route.authTimeout).isNull()
        route.invalidate(host)
        assertThat(route.endpoint(host)).isEqualTo(SshEndpoint("54.1.2.3", 22))
    }

    @Test
    fun `a regional ssm route starts its sessions in the region it is asked for, not the profile region`() {
        useTransport(SshTransport.Ssm)

        getKoin().get<RegionalSsmRoutes>().forRegion("eu-west-3", Constants.Network.SSH_PORT).use { route ->
            assertThat(route.proxyCommand(host)).contains("--target i-0abc", "--region eu-west-3").doesNotContain("us-west-2")
        }
    }

    @Test
    fun `under ssm only another region gets remote operations of its own`() {
        useTransport(SshTransport.Ssm)
        // The shared connections need the profile key; this test only asks which route a region gets.
        getKoin().loadModules(listOf(module { single<SSHConnectionProvider> { mock() } }), allowOverride = true)
        val regional = getKoin().get<RegionalRemoteOperations>()

        regional.forRegion("us-west-2").use { assertThat(it).isInstanceOf(RegionRemote.Shared::class.java) }
        regional.forRegion("eu-west-3").use { assertThat(it).isInstanceOf(RegionRemote.Own::class.java) }
    }

    @Test
    fun `the route can be built before the profile exists and fails only when it is used`() {
        getKoin().get<ProfileStore>().file.delete()

        val route = getKoin().get<SshRoute>()

        assertThatThrownBy { route.proxyCommand(host) }
            .hasStackTraceContaining("No profile found")
    }

    private fun useTransport(transport: SshTransport) {
        getKoin().get<ProfileStore>().update { profile -> profile.withAws { it.copy(sshTransport = transport) } }
    }
}
