package com.rustyrazorblade.easydblab.providers.aws

import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsCredentials
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The SDK credentials provider [credentialsProviderFor] builds for each credential form a profile can hold. */
class AwsCredentialsProvidersTest {
    @TempDir
    lateinit var awsDir: File

    @Test
    fun `an access key resolves to exactly that key pair`() {
        val provider = credentialsProviderFor(AwsCredentials.AccessKey("AKIDEXAMPLE", "secret-example"))

        val resolved = provider.resolveCredentials()

        assertThat(resolved.accessKeyId()).isEqualTo("AKIDEXAMPLE")
        assertThat(resolved.secretAccessKey()).isEqualTo("secret-example")
    }

    @Test
    fun `an AWS CLI profile resolves to that profile's keys, not another profile's`() {
        val credentialsFile =
            File(awsDir, "credentials").apply {
                writeText(
                    """
                    [default]
                    aws_access_key_id = AKIDDEFAULT
                    aws_secret_access_key = secret-default

                    [lab]
                    aws_access_key_id = AKIDLAB
                    aws_secret_access_key = secret-lab
                    """.trimIndent(),
                )
            }
        val configFile = File(awsDir, "config").apply { writeText("") }

        val resolved =
            withProfileFiles(credentialsFile, configFile) {
                credentialsProviderFor(AwsCredentials.AwsProfile("lab")).resolveCredentials()
            }

        assertThat(resolved.accessKeyId()).isEqualTo("AKIDLAB")
        assertThat(resolved.secretAccessKey()).isEqualTo("secret-lab")
    }

    // The SDK finds the profile files through these system properties; the test points them at its
    // own files and restores them, so it never reads the machine's ~/.aws files.
    private fun <T> withProfileFiles(
        credentials: File,
        config: File,
        block: () -> T,
    ): T {
        val settings = mapOf("aws.sharedCredentialsFile" to credentials.absolutePath, "aws.configFile" to config.absolutePath)
        val previous = settings.keys.associateWith { System.getProperty(it) }
        settings.forEach { (key, value) -> System.setProperty(key, value) }
        return try {
            block()
        } finally {
            previous.forEach { (key, value) -> value?.let { System.setProperty(key, it) } ?: System.clearProperty(key) }
        }
    }
}
