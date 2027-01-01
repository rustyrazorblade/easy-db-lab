package com.rustyrazorblade.easydblab.commands.profile

import com.rustyrazorblade.easydblab.annotations.TargetLess
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.ProfileFileCheck
import com.rustyrazorblade.easydblab.common.ProfileSource
import com.rustyrazorblade.easydblab.configuration.TargetPlugins
import com.rustyrazorblade.easydblab.configuration.profile.Profile
import com.rustyrazorblade.easydblab.configuration.profile.ProfileFileException
import com.rustyrazorblade.easydblab.configuration.profile.ProfileFileRemedy
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.services.Binding
import com.rustyrazorblade.easydblab.services.WorkspaceBinding
import io.github.oshai.kotlinlogging.KotlinLogging
import org.koin.core.component.inject
import picocli.CommandLine.Command

/**
 * The three states the active profile can be in.
 *
 * A sum type rather than a nullable [Profile], because "absent" and "present but undecodable"
 * produce different reports and a `Profile?` cannot tell them apart.
 */
sealed interface ProfileSettings {
    /** The profile file exists and decoded into a [Profile]. */
    data class Loaded(
        val profile: Profile,
    ) : ProfileSettings

    /** No profile is saved: the profile has never been set up. */
    data object Missing : ProfileSettings

    /**
     * A profile file exists but could not be read, decoded, written or locked; [path] is the file
     * that failed and [reason] the store's message, which never holds the file's text. [remedy] is
     * the store's word on what fixes it: the report names setup only when setup repairs the failure.
     */
    data class Failed(
        val path: String,
        val reason: String,
        val remedy: ProfileFileRemedy,
    ) : ProfileSettings
}

/**
 * Reports the active profile: its name and where the name came from, this directory's binding when it
 * cannot be read or is missing beside a `state.json` (every target command then refuses), a
 * `default-profile` that matters to it and cannot be read (both read now), its directory, its file
 * `profile.yaml`, its destination and the settings it holds.
 *
 * When only the `settings.yaml` of an earlier release exists, the store's load converts it into
 * `profile.yaml`, as any command would, and leaves `settings.yaml` as it was.
 *
 * Carries no requirement annotation on purpose. The command executor's `ProfileSetupGate` responds to
 * `@RequireProfileSetup` by running profile setup and exiting, which would replace this command's
 * report with an interactive prompt — the opposite of what it exists to do. Adding one "for
 * consistency" breaks the command.
 *
 * It also never touches `clusterState`. `PicoBaseCommand` exposes that as `by lazy`, so leaving it
 * unnamed is what lets the command run in any working directory, with no cluster workspace present.
 * It only asks whether a `state.json` exists, which loads nothing.
 *
 * Uses `println()` directly: this is a read-only display command, so nothing happened that an
 * external system would need to hear about.
 */
@TargetLess
@Command(
    name = "show",
    description = ["Show the active profile's name, directory, and settings"],
    mixinStandardHelpOptions = true,
)
class ProfileShow : PicoBaseCommand() {
    private val profileStore: ProfileStore by inject()
    private val profileFiles: ProfileFileCheck by inject()
    private val binding: WorkspaceBinding by inject()
    private val plugins: TargetPlugins by inject()

    override fun execute() {
        val settings =
            if (!profileStore.isSetup()) {
                ProfileSettings.Missing
            } else {
                try {
                    ProfileSettings.Loaded(profileStore.load())
                } catch (e: ProfileFileException) {
                    log.warn { "Could not use a file of the profile ${context.profile}: ${e::class.simpleName}" }
                    ProfileSettings.Failed(e.file.absolutePath, e.reason, e.remedy)
                }
            }

        // The same property the setup flow uses to decide whether to ask the AxonOps and Tailscale questions.
        val vmSettings = (settings as? ProfileSettings.Loaded)?.let { plugins.forType(it.profile.destination.kind).isVm } ?: true

        println(
            buildReport(
                context.profile,
                context.profileDir.absolutePath,
                settings,
                context.activeProfile.source,
                fileProblems(),
                vmSettings,
            ),
        )
    }

    /** Each profile file that cannot be used, the binding's first: every target command here refuses over it. */
    private fun fileProblems(): List<String> {
        val state = binding.state()
        val bindingProblem =
            when (val current = state.binding) {
                is Binding.Unreadable -> current.problem.toDisplayString()
                Binding.Unbound -> if (state.holdsCluster) binding.missingBinding().toDisplayString() else null
                is Binding.Bound -> null
            }
        return listOfNotNull(bindingProblem, profileFiles.problem(context.activeProfile)?.toDisplayString())
    }

    companion object {
        private val log = KotlinLogging.logger {}

        /** The width of a setting's name column, so the values line up under `email` and `destination`. */
        private const val SHOWN_NAME_WIDTH = 15

        /**
         * Renders the whole report as one string.
         *
         * Deliberately does not call any masking helper. `SetupPrompts.maskValue()` renders a
         * secret as its first character followed by asterisks, which is still a leak; credentials
         * are reported only by their form, and the feature blocks only as `ENABLED` / `DISABLED`.
         * [vmSettings] is whether the destination's target is a VM: only then do AxonOps and Tailscale apply, and
         * only then does the report show them.
         */
        fun buildReport(
            profileName: String,
            profileDir: String,
            settings: ProfileSettings,
            source: ProfileSource = ProfileSource.BUILT_IN,
            problems: List<String> = emptyList(),
            vmSettings: Boolean = true,
        ): String {
            val header =
                """
                |Profile:   $profileName (from ${source.displayName})
                |Directory: $profileDir
                |File:      $profileDir/${Constants.ConfigPaths.PROFILE_FILE}
                """.trimMargin()

            val body =
                when (settings) {
                    is ProfileSettings.Loaded -> settingsBlock(settings.profile, vmSettings)
                    ProfileSettings.Missing ->
                        """
                        |This profile is not configured.
                        |${ProfileFileRemedy.RUN_SETUP.hint}
                        """.trimMargin()
                    is ProfileSettings.Failed ->
                        """
                        |This profile is configured but its file could not be used:
                        |  ${settings.path}
                        |  ${settings.reason}
                        |${settings.remedy.hint}
                        """.trimMargin()
                }

            val fileProblems = problems.joinToString("") { "\n\n$it" }
            return "$header$fileProblems\n\n$body"
        }

        private fun settingsBlock(
            profile: Profile,
            vmSettings: Boolean,
        ): String {
            val identity =
                listOf(row("email", orNotSet(profile.email)), row("destination", profile.destination.displayName)) +
                    profile.destination.shown.map { row(it.name, orNotSet(it.value)) }
            if (!vmSettings) return identity.joinToString("\n")
            val features = listOf(row("AxonOps", flag(profile.isAxonOpsEnabled)), row("Tailscale", flag(profile.isTailscaleEnabled)))
            return (identity + "" + features).joinToString("\n")
        }

        /** One setting line: the name in its column, always followed by at least one space, then the value. */
        private fun row(
            name: String,
            value: String,
        ): String = "  ${name.padEnd(SHOWN_NAME_WIDTH - 1)} $value"

        private fun flag(enabled: Boolean): String = if (enabled) "ENABLED" else "DISABLED"

        private fun orNotSet(value: String): String = value.ifBlank { "(not set)" }
    }
}
