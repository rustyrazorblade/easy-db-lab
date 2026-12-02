package com.rustyrazorblade.easydblab.providers.aws.ssm

import com.rustyrazorblade.easydblab.configuration.SshTransport
import com.rustyrazorblade.easydblab.providers.ssh.RegionRemote
import com.rustyrazorblade.easydblab.providers.ssh.RemoteOperationsService
import com.rustyrazorblade.easydblab.providers.ssh.SshRoute
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.kotlin.mock
import java.util.concurrent.atomic.AtomicInteger

/**
 * The AWS rule for which regions get remote operations of their own: under direct, or in the profile
 * region, the shared service already reaches the hosts; under ssm, another region gets a route of
 * its own, because a Session Manager session reaches only instances in its own region.
 */
internal class AwsRegionalRemoteOperationsTest {
    private val shared: RemoteOperationsService = mock()
    private val routesBuilt = AtomicInteger()

    @ParameterizedTest(name = "{0} in {1} uses its own route: {2}")
    @MethodSource("routing")
    fun `only ssm outside the profile region gets a route of its own`(
        transport: SshTransport,
        region: String,
        ownRoute: Boolean,
    ) {
        val operations =
            regionalRemoteOperationsFor(
                shared = shared,
                transport = transport,
                profileRegion = PROFILE_REGION,
                ssmRouteFor = {
                    routesBuilt.incrementAndGet()
                    mock<SshRoute>()
                },
                connectionsOver = { mock() },
            )

        operations.forRegion(region).use { remote ->
            when (remote) {
                is RegionRemote.Shared -> assertThat(remote.operations).isSameAs(shared)
                is RegionRemote.Own -> assertThat(remote.operations).isNotSameAs(shared)
            }
            assertThat(remote is RegionRemote.Own).isEqualTo(ownRoute)
        }
        assertThat(routesBuilt).hasValue(if (ownRoute) 1 else 0)
    }

    companion object {
        private const val PROFILE_REGION = "us-west-2"
        private const val OTHER_REGION = "us-east-2"

        @JvmStatic
        fun routing(): List<Arguments> =
            listOf(
                Arguments.of(SshTransport.Direct, PROFILE_REGION, false),
                Arguments.of(SshTransport.Direct, OTHER_REGION, false),
                Arguments.of(SshTransport.Ssm, PROFILE_REGION, false),
                Arguments.of(SshTransport.Ssm, OTHER_REGION, true),
            )
    }
}
