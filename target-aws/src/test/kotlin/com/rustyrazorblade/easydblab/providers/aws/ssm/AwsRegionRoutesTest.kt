package com.rustyrazorblade.easydblab.providers.aws.ssm

import com.rustyrazorblade.easydblab.configuration.SshTransport
import com.rustyrazorblade.easydblab.providers.ssh.SshRoute
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.kotlin.mock

/**
 * The AWS rule for which regions get a route of their own: under direct, or in the profile region,
 * the shared route already reaches the hosts; under ssm, another region gets a route of its own,
 * built for that region, because a Session Manager session reaches only instances in its own region.
 */
internal class AwsRegionRoutesTest {
    @ParameterizedTest(name = "{0} in {1} uses its own route: {2}")
    @MethodSource("routing")
    fun `only ssm outside the profile region gets a route of its own`(
        transport: SshTransport,
        region: String,
        ownRoute: Boolean,
    ) {
        val built = mutableListOf<String>()
        val regionRoute = mock<SshRoute>()
        val routes =
            awsRegionRoutes(
                transport = transport,
                profileRegion = PROFILE_REGION,
                ssmRouteFor = { forRegion ->
                    built += forRegion
                    regionRoute
                },
            )

        val route = routes.ownRouteFor(region)

        assertThat(route).isEqualTo(if (ownRoute) regionRoute else null)
        assertThat(built).isEqualTo(if (ownRoute) listOf(region) else emptyList())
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
