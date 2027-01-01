package com.rustyrazorblade.easydblab.commands.profile

import com.rustyrazorblade.easydblab.common.ProfileSource
import com.rustyrazorblade.easydblab.configuration.Location
import com.rustyrazorblade.easydblab.configuration.SshTransport
import com.rustyrazorblade.easydblab.configuration.profile.AxonOps
import com.rustyrazorblade.easydblab.configuration.profile.Destination
import com.rustyrazorblade.easydblab.configuration.profile.FixtureDestination
import com.rustyrazorblade.easydblab.configuration.profile.FixtureLocation
import com.rustyrazorblade.easydblab.configuration.profile.Profile
import com.rustyrazorblade.easydblab.configuration.profile.ProfileFileRemedy
import com.rustyrazorblade.easydblab.configuration.profile.ShownSetting
import com.rustyrazorblade.easydblab.configuration.profile.Tailscale
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsCredentials
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsDestination
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsLocation
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.util.stream.Stream

/**
 * Tests the report text `profile show` produces.
 *
 * `buildReport` is a pure function, so these tests assert on the returned string rather than
 * capturing stdout. What the report text cannot prove — the picocli tree, the command's
 * annotations, which collaborators the lifecycle touched — lives in [ProfileCommandGroupTest].
 */
class ProfileShowTest {
    companion object {
        private const val PROFILE_NAME = "default"
        private const val PROFILE_DIR = "/home/tester/.easy-db-lab/profiles/default"
        private const val POSIX_HINT = "Put the profile directory on a file system with POSIX permissions"

        // Sentinels chosen so they cannot appear in the report by coincidence.
        private const val ACCESS_KEY = "SENTINELACCESSKEYVALUE"
        private const val SECRET = "SENTINELSECRETVALUE"
        private const val AXONOPS_KEY = "SENTINELAXONOPSKEYVALUE"
        private const val TAILSCALE_ID = "SENTINELTAILSCALEIDVALUE"
        private const val TAILSCALE_SECRET = "SENTINELTAILSCALESECRETVALUE"
        private val SECRETS = listOf(ACCESS_KEY, SECRET, AXONOPS_KEY, TAILSCALE_ID, TAILSCALE_SECRET)

        private val NAMED = AwsCredentials.AwsProfile("tester-aws-profile")
        private val KEYS = AwsCredentials.AccessKey(ACCESS_KEY, SECRET)

        private fun profile(
            credentials: AwsCredentials = NAMED,
            axonOps: AxonOps? = AxonOps("tester-org", AXONOPS_KEY),
            tailscale: Tailscale? = Tailscale(TAILSCALE_ID, TAILSCALE_SECRET),
            sshTransport: SshTransport = SshTransport.Direct,
        ) = Profile(
            email = "tester@example.com",
            destination =
                AwsDestination(
                    location = AwsLocation("eu-central-1"),
                    credentials = credentials,
                    keyName = "tester-keypair",
                    accountBucket = "tester-account-bucket",
                    sshTransport = sshTransport,
                ),
            tailscale = tailscale,
            axonOps = axonOps,
        )

        private fun reportFor(profile: Profile) = ProfileShow.buildReport(PROFILE_NAME, PROFILE_DIR, ProfileSettings.Loaded(profile))

        @JvmStatic
        fun credentialForms(): Stream<Arguments> =
            Stream.of(
                Arguments.of(NAMED, "credentials\\s+aws-profile tester-aws-profile"),
                Arguments.of(KEYS, "credentials\\s+access-key\\s*\n"),
            )

        /** Each row: the blocks, then whether AxonOps and Tailscale read ENABLED. */
        @JvmStatic
        fun featureBlocks(): Stream<Arguments> =
            Stream.of(
                Arguments.of("both blocks complete", AxonOps("org", AXONOPS_KEY), Tailscale(TAILSCALE_ID, TAILSCALE_SECRET), true, true),
                Arguments.of("no blocks", null, null, false, false),
                Arguments.of("AxonOps key blank", AxonOps("org", ""), Tailscale(TAILSCALE_ID, TAILSCALE_SECRET), false, true),
                Arguments.of("AxonOps org blank", AxonOps("", AXONOPS_KEY), null, false, false),
                Arguments.of("AxonOps key whitespace", AxonOps("org", "   "), null, false, false),
                Arguments.of("Tailscale id empty", null, Tailscale("", TAILSCALE_SECRET), false, false),
                Arguments.of("Tailscale secret whitespace", null, Tailscale(TAILSCALE_ID, "   "), false, false),
            )

        /** Each row: whether the failure is an unknown key, the hint the report gives, and the one it must not. */
        @JvmStatic
        fun failureHints(): Stream<Arguments> =
            Stream.of(
                Arguments.of(
                    ProfileFileRemedy.RUN_SETUP,
                    "easy-db-lab profile setup",
                    listOf("Fix or remove that key", "Fix the file", POSIX_HINT),
                ),
                Arguments.of(
                    ProfileFileRemedy.FIX_KEY,
                    "Fix or remove that key in the file",
                    listOf("profile setup", "Fix the file", POSIX_HINT),
                ),
                Arguments.of(ProfileFileRemedy.FIX_FILE, "Fix the file", listOf("profile setup", "Fix or remove that key", POSIX_HINT)),
                Arguments.of(
                    ProfileFileRemedy.POSIX_FILE_SYSTEM,
                    POSIX_HINT,
                    listOf("profile setup", "Fix the file", "Fix or remove that key"),
                ),
            )

        private fun flag(enabled: Boolean) = if (enabled) "ENABLED" else "DISABLED"
    }

    /** Control: leave the destination line out of the report; the `destination` pattern fails. */
    @Test
    fun `report names the profile, its directory, its file, the destination and every visible setting`() {
        val report = reportFor(profile())

        assertThat(report)
            .contains(PROFILE_NAME)
            .contains("$PROFILE_DIR/profile.yaml")
            .containsPattern("email\\s+tester@example.com")
            .containsPattern("destination\\s+AWS")
            .containsPattern("region\\s+eu-central-1")
            .containsPattern("keyName\\s+tester-keypair")
            .containsPattern("accountBucket\\s+tester-account-bucket")
            .containsPattern("sshTransport\\s+direct")
    }

    /**
     * The AWS rows come from the destination's own `shown` list now, and read byte for byte as the
     * report printed them when it named AWS itself.
     *
     * Control: pad the names to 14 columns; the block no longer matches.
     */
    @Test
    fun `the AWS destination block is the one the report always printed`() {
        val expected =
            "  region         eu-central-1\n" +
                "  credentials    aws-profile tester-aws-profile\n" +
                "  keyName        tester-keypair\n" +
                "  accountBucket  tester-account-bucket\n" +
                "  sshTransport   direct\n"

        assertThat(reportFor(profile())).contains(expected)
    }

    /** Control: render the AWS rows for every destination; the fixture's rows are missing. */
    @Test
    fun `another destination shows its own rows`() {
        val fixture = Profile(email = "tester@example.com", destination = FixtureDestination(FixtureLocation("lab")))

        assertThat(reportFor(fixture))
            .containsPattern("destination\\s+Fixture")
            .contains("  place          lab\n")
            .containsPattern("endpoint\\s+\\(not set\\)")
            .doesNotContain("region")
    }

    /** A destination that shows the given rows, for the layout cases no real destination has. */
    private class RowsDestination(
        override val shown: List<ShownSetting>,
    ) : Destination {
        override val kind: String = "rows"
        override val displayName: String = "Rows"
        override val location: Location = FixtureLocation("lab")
    }

    /** Control: pad the names to the full column with no separator; the long name runs into its value. */
    @Test
    fun `a name as wide as the column is still followed by a space`() {
        val profile =
            Profile(email = "tester@example.com", destination = RowsDestination(listOf(ShownSetting("accountBucketRegion", "us-west-2"))))

        assertThat(reportFor(profile)).contains("  accountBucketRegion us-west-2\n")
    }

    /** Control: keep the destination block as one line of the template; an empty block prints a blank line. */
    @Test
    fun `a destination that shows no rows adds no line`() {
        val profile = Profile(email = "tester@example.com", destination = RowsDestination(emptyList()))

        assertThat(reportFor(profile)).contains("  destination    Rows\n\n  AxonOps        DISABLED\n")
    }

    /** Control: print the access key secret masked by SetupPrompts.maskValue; the `****` check fails. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("credentialForms")
    fun `credentials show their form and never a secret`(
        credentials: AwsCredentials,
        expectedLine: String,
    ) {
        val report = reportFor(profile(credentials = credentials))

        assertThat(report).containsPattern(expectedLine)
        SECRETS.forEach { assertThat(report).doesNotContain(it) }
        // SetupPrompts.maskValue renders "S****"; a report that reused it would leak a fragment.
        assertThat(report).doesNotContain("****")
    }

    /** Control: show a feature enabled when its block exists; the half-set rows fail. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("featureBlocks")
    fun `feature flags follow the block rules`(
        description: String,
        axonOps: AxonOps?,
        tailscale: Tailscale?,
        axonOpsEnabled: Boolean,
        tailscaleEnabled: Boolean,
    ) {
        val report = reportFor(profile(axonOps = axonOps, tailscale = tailscale))

        assertThat(report)
            .describedAs(description)
            .containsPattern("AxonOps\\s+${flag(axonOpsEnabled)}")
            .containsPattern("Tailscale\\s+${flag(tailscaleEnabled)}")
    }

    /**
     * AxonOps and Tailscale apply only to a VM target, so a destination whose target is not a VM shows neither line.
     *
     * Control: show the two lines whatever the target; the non-VM row fails.
     */
    @ParameterizedTest(name = "VM target: {0}")
    @ValueSource(booleans = [true, false])
    fun `AxonOps and Tailscale show only for a VM target`(vm: Boolean) {
        val report = ProfileShow.buildReport(PROFILE_NAME, PROFILE_DIR, ProfileSettings.Loaded(profile()), vmSettings = vm)

        if (vm) {
            assertThat(report).containsPattern("AxonOps\\s+ENABLED").containsPattern("Tailscale\\s+ENABLED")
        } else {
            assertThat(report).doesNotContain("AxonOps", "Tailscale").containsPattern("destination\\s+AWS")
        }
    }

    /** Control: print the transport's enum name; the line reads `Ssm` and the pattern fails. */
    @Test
    fun `SSH transport reads ssm once the profile selects it`() {
        assertThat(reportFor(profile(sshTransport = SshTransport.Ssm))).containsPattern("sshTransport\\s+ssm")
    }

    /** Control: drop the setup hint from the missing report; the test fails. */
    @Test
    fun `a missing profile reports it as not configured and names profile setup`() {
        val report = ProfileShow.buildReport(PROFILE_NAME, PROFILE_DIR, ProfileSettings.Missing)

        assertThat(report)
            .contains(PROFILE_NAME)
            .contains(PROFILE_DIR)
            .contains("not configured")
            .contains("easy-db-lab profile setup")
    }

    /**
     * A failure names the file, the reason and one hint. Only a failure setup repairs names setup; an
     * unknown key gets "fix or remove", and a file setup cannot parse gets "fix the file".
     *
     * Control: print the setup hint for every failure; the two rows that are not RUN_SETUP fail. Print
     * the profile directory instead of the failing file's path; every row fails.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("failureHints")
    fun `a failed profile file names the file, the reason and the one hint that fits`(
        remedy: ProfileFileRemedy,
        hint: String,
        otherHints: List<String>,
    ) {
        val file = "$PROFILE_DIR/profile.yaml"
        val reason = "line 4, column 3: field destination: unknown key 'accountBuket'. Known keys: accountBucket"
        val report = ProfileShow.buildReport(PROFILE_NAME, PROFILE_DIR, ProfileSettings.Failed(file, reason, remedy))

        val body = report.substringAfter("could not be used:")
        assertThat(body).startsWith("\n  $file\n  $reason\n")
        assertThat(body.split(hint)).describedAs("hint occurrences").hasSize(2)
        otherHints.forEach { assertThat(body).doesNotContain(it) }
    }

    /** Control: print the name only; every source's row fails. */
    @ParameterizedTest
    @EnumSource(ProfileSource::class)
    fun `the report names the source`(source: ProfileSource) {
        val report = ProfileShow.buildReport(PROFILE_NAME, PROFILE_DIR, ProfileSettings.Missing, source)

        assertThat(report.lines().first()).isEqualTo("Profile:   $PROFILE_NAME (from ${source.displayName})")
    }
}
