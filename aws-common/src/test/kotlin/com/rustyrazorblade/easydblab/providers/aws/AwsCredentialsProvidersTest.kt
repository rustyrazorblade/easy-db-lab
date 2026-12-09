package com.rustyrazorblade.easydblab.providers.aws

import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsCredentials
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider

/** The SDK credentials provider [credentialsProviderFor] builds for each credential form a profile can hold. */
class AwsCredentialsProvidersTest {
    @Test
    fun `an access key resolves to exactly that key pair`() {
        val provider = credentialsProviderFor(AwsCredentials.AccessKey("AKIDEXAMPLE", "secret-example"))

        val resolved = provider.resolveCredentials()

        assertThat(resolved.accessKeyId()).isEqualTo("AKIDEXAMPLE")
        assertThat(resolved.secretAccessKey()).isEqualTo("secret-example")
    }

    @Test
    fun `an AWS CLI profile is read through the SDK's profile provider for that profile`() {
        val provider = credentialsProviderFor(AwsCredentials.AwsProfile("lab"))

        assertThat(provider).isInstanceOf(ProfileCredentialsProvider::class.java)
        assertThat(provider.toString()).contains("profileName=lab")
    }
}
