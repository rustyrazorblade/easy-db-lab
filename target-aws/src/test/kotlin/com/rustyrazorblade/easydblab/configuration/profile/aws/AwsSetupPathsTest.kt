package com.rustyrazorblade.easydblab.configuration.profile.aws

import com.rustyrazorblade.easydblab.configuration.profile.SavedSetup
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The map between an AWS profile's dotted paths and the earlier file's flat keys, in both directions. */
class AwsSetupPathsTest {
    private val flatWithProfile =
        mapOf(
            "email" to "user@example.com",
            "region" to "eu-west-1",
            "awsProfile" to "lab",
            "keyName" to "kp",
            "s3Bucket" to "bucket",
            "sshTransport" to "ssm",
            "tailscaleClientId" to "id",
            "tailscaleClientSecret" to "ts-secret",
            "tailscaleTag" to "tag:lab",
            "axonOpsOrg" to "org",
            "axonOpsKey" to "ax-key",
        )

    @Test
    fun `every flat key maps to its path and back, with the type aws`() {
        val paths = AwsSetupPaths.setupPaths(flatWithProfile)

        assertThat(paths)
            .containsEntry(SavedSetup.DESTINATION_TYPE_PATH, AwsDestination.TYPE)
            .containsEntry("destination.location.region", "eu-west-1")
            .containsEntry("destination.credentials.type", "aws-profile")
            .containsEntry("destination.credentials.name", "lab")
            .containsEntry("tailscale.clientSecret", "ts-secret")
            .containsEntry("axonOps.key", "ax-key")
        assertThat(AwsSetupPaths.setupValues(paths)).isEqualTo(flatWithProfile)
    }

    /**
     * Control: let a present key pair win over the profile name; the type is `access-key`. Drop the
     * pair when the profile wins; the saved key is not offered back.
     */
    @Test
    fun `a named profile wins over a key pair, which is kept to prefill the key prompts`() {
        val paths = AwsSetupPaths.setupPaths(mapOf("awsProfile" to "lab", "awsAccessKey" to "AKIA", "awsSecret" to "s"))

        assertThat(paths).containsEntry("destination.credentials.type", "aws-profile")
        assertThat(AwsSetupPaths.setupValues(paths)).containsExactlyInAnyOrderEntriesOf(
            mapOf("awsProfile" to "lab", "awsAccessKey" to "AKIA", "awsSecret" to "s"),
        )
    }

    @Test
    fun `one key of the pair keeps the pair, and a blank profile name with no pair is kept blank`() {
        val keyOnly = AwsSetupPaths.setupPaths(mapOf("awsProfile" to "", "awsAccessKey" to "AKIA"))
        val blankProfile = AwsSetupPaths.setupPaths(mapOf("awsProfile" to ""))

        assertThat(keyOnly).containsEntry("destination.credentials.type", "access-key")
        assertThat(AwsSetupPaths.setupValues(keyOnly)).containsExactlyInAnyOrderEntriesOf(mapOf("awsAccessKey" to "AKIA"))
        assertThat(AwsSetupPaths.setupValues(blankProfile)).containsExactlyInAnyOrderEntriesOf(mapOf("awsProfile" to ""))
    }

    /** Control: read the profile name whatever the type; the stray name comes back. */
    @Test
    fun `the credentials read from a profile yaml follow its type`() {
        val paths =
            mapOf(
                "destination.credentials.type" to "access-key",
                "destination.credentials.accessKeyId" to "AKIA",
                "destination.credentials.secretAccessKey" to "s",
                "destination.credentials.name" to "stray",
            )

        assertThat(AwsSetupPaths.setupValues(paths)).containsExactlyInAnyOrderEntriesOf(mapOf("awsAccessKey" to "AKIA", "awsSecret" to "s"))
    }

    @Test
    fun `no credentials and no type give no credential keys`() {
        assertThat(AwsSetupPaths.setupValues(mapOf("email" to "e"))).containsExactlyInAnyOrderEntriesOf(mapOf("email" to "e"))
        assertThat(AwsSetupPaths.setupPaths(emptyMap())).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                SavedSetup.DESTINATION_TYPE_PATH to AwsDestination.TYPE,
            ),
        )
    }
}
