package com.rustyrazorblade.easydblab.configuration.eks

import com.rustyrazorblade.easydblab.configuration.TargetPlugins
import com.rustyrazorblade.easydblab.configuration.profile.Profile
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.SetupBridgeDoubles
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsCredentials
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * A profile setup saves before the bucket exists reads back as the EKS type, which is how a re-run of
 * setup knows to finish it.
 */
class AwsEksDestinationRoundTripTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun `a profile with a blank bucket round trips and reads back as the aws-eks type`() {
        val store = ProfileStore(dir, TargetPlugins.load().serializers, SetupBridgeDoubles.NoEarlierProfile)
        val profile =
            Profile("owner@example.test", AwsEksDestination(AwsEksLocation("us-west-2"), AwsCredentials.AccessKey("id", "secret")))

        store.replace(profile)

        assertThat(store.load()).isEqualTo(profile)
        assertThat(store.loadForSetup()?.type).isEqualTo(AwsEksDestination.TYPE)
        assertThat(store.loadForSetup()?.paths).containsEntry("destination.location.region", "us-west-2")
    }
}
