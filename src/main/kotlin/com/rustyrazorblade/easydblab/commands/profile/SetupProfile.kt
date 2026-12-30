package com.rustyrazorblade.easydblab.commands.profile

import com.rustyrazorblade.easydblab.annotations.TargetLess
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.common.AccountDefaultProfile
import com.rustyrazorblade.easydblab.common.ActiveProfile
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.ProfileFileCheck
import com.rustyrazorblade.easydblab.common.ProfileName
import com.rustyrazorblade.easydblab.common.ProfileSource
import com.rustyrazorblade.easydblab.common.ProfileSourceProblem
import com.rustyrazorblade.easydblab.common.StoredProfileName
import com.rustyrazorblade.easydblab.configuration.PreviewDestinations
import com.rustyrazorblade.easydblab.configuration.TargetPlugin
import com.rustyrazorblade.easydblab.configuration.TargetPlugins
import com.rustyrazorblade.easydblab.configuration.profile.DestinationSetup
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.configuration.profile.SavedSetup
import com.rustyrazorblade.easydblab.configuration.profile.SetupFlowLookup
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.output.NoInteractiveTerminalException
import com.rustyrazorblade.easydblab.output.SetupPrompts
import com.rustyrazorblade.easydblab.services.Binding
import com.rustyrazorblade.easydblab.services.ProfileRestartRequest
import com.rustyrazorblade.easydblab.services.WorkspaceBinding
import com.rustyrazorblade.easydblab.services.refuseUnreadableProfileFile
import com.rustyrazorblade.easydblab.setup.setupApplication
import org.koin.core.Koin
import org.koin.core.KoinApplication
import org.koin.core.component.inject
import org.koin.core.error.DefinitionOverrideException
import picocli.CommandLine.Command
import picocli.CommandLine.Option

/**
 * Sets up the active profile interactively: the destination picker.
 *
 * A profile has exactly one destination. A saved profile runs the setup flow of the destination it
 * names and reads no preview gate, so choosing another destination means another profile name. A new
 * profile picks one of the enabled destinations ([PreviewDestinations]): with one, it states it
 * (`Destination: AWS`) and asks nothing; with more, it asks, and a blank answer picks the first
 * complete one. The flow's welcome text prints before the destination line.
 *
 * The chosen destination's flow runs in its own Koin application ([setupApplication]), built from
 * the plugin's setup module and the root objects every flow may use, and closed when the flow
 * returns or fails. The picker names no destination type: it finds the plugin by `type`.
 *
 * Setup has two parts. The shared part ([SharedSetupPart]) asks the email before the destination's
 * flow runs, and, only for a target that is a VM, the AxonOps and Tailscale settings after it. The
 * flow is the destination part and asks no shared question. `--overwrite` asks whether to start a
 * saved profile again, and on yes runs the picker and the full setup with nothing prefilled.
 *
 * `--name` picks the profile to set up. The graph is built over the startup profile, so outside the
 * REPL a `--name` that is not yet the active profile records a [ProfileRestartRequest] and returns:
 * the composition root runs the CLI once more with that profile active ([ProfileSource.COMMAND_OPTION]),
 * and that run's setup does the work. Setup never binds a directory and never changes the account
 * default; it prints how to make the profile the default when it is not. Setup refuses to run when a
 * profile file the active profile's resolution depends on cannot be read ([ProfileFileCheck]), and
 * in the REPL, whose profile is fixed, when a `--name` is not the active profile.
 */
@TargetLess
@Command(
    name = "setup",
    description = ["Set up user profile interactively"],
)
class SetupProfile : PicoBaseCommand() {
    private val profileStore: ProfileStore by inject()
    private val plugins: TargetPlugins by inject()
    private val previews: PreviewDestinations by inject()
    private val prompts: SetupPrompts by inject()
    private val profileFiles: ProfileFileCheck by inject()
    private val binding: WorkspaceBinding by inject()
    private val accountDefault: AccountDefaultProfile by inject()
    private val restart: ProfileRestartRequest by inject()
    private val shared by lazy { SharedSetupPart(prompts, profileStore, eventBus) }

    /** The profile to set up, or null for the active profile. */
    @Option(
        names = ["--name"],
        description = ["The profile to set up (letters, digits, '_' and '-'); it does not change the default profile"],
    )
    var name: String? = null

    /** Starts a saved profile again, after a confirmation: every question is asked with no saved value as its default. */
    @Option(
        names = ["--overwrite"],
        description = ["Start a saved profile again: ask every question with no saved value as its default"],
    )
    var overwrite: Boolean = false

    override fun execute() {
        if (requestedRestart()) return
        requireResolvableName()
        val saved = profileStore.loadForSetup()
        val savedPlugin = saved?.type?.let { plugins.forType(it) }
        try {
            when {
                saved != null && overwrite -> {
                    if (context.isInteractive) refuseOverwriteInRepl()
                    if (!confirmStartAgain(saved, savedPlugin)) {
                        println("Profile ${context.profile} not changed.")
                        return
                    }
                    run(pick(), null, picked = true, replaced = saved)
                }
                savedPlugin == null -> run(pick(), saved, picked = true)
                else -> run(savedPlugin, saved, picked = false)
            }
        } catch (e: NoInteractiveTerminalException) {
            refuseNoTerminal(e)
        }
        printNextStep()
    }

    /**
     * Asks whether to start the saved profile again; false (the default) ends setup with nothing
     * changed. The warning comes first: the CLI cannot list the workspaces bound to the profile, so it
     * does not refuse, and a later command in such a workspace refuses instead.
     */
    private fun confirmStartAgain(
        saved: SavedSetup,
        savedPlugin: TargetPlugin?,
    ): Boolean {
        println(START_AGAIN_WARNING)
        val destination = savedPlugin?.displayName ?: saved.type ?: "no destination"
        return prompts.askUntilValid("Start profile ${context.profile} ($destination) again? (yes/no)", "no") { answer ->
            when (answer.trim().lowercase()) {
                "", "n", "no" -> SetupPrompts.Answer.Accepted(false)
                "y", "yes" -> SetupPrompts.Answer.Accepted(true)
                else -> SetupPrompts.Answer.Rejected("answer yes or no")
            }
        }
    }

    /**
     * Fails `--overwrite` in the REPL. The new profile may change the region or the account, and the
     * REPL's clients read the profile once, so the setup would create resources with the old ones.
     */
    private fun refuseOverwriteInRepl(): Nothing {
        val event = Event.Setup.SetupOverwriteInRepl(context.profile)
        eventBus.emit(event)
        throw CommandFailedException(event.toDisplayString())
    }

    /** Fails setup when a flow asked for a hidden answer and the process has no terminal to read it from. */
    private fun refuseNoTerminal(failure: NoInteractiveTerminalException): Nothing {
        val event = Event.Setup.InteractiveTerminalRequired(context.profile, failure.prompt)
        eventBus.emit(event)
        throw CommandFailedException(event.toDisplayString(), failure)
    }

    /**
     * Outside the REPL, asks for one more run over a `--name` that is not yet the active profile and
     * returns true; setup then runs in that run. A name that breaks the rule fails here, in the REPL
     * too. The source, not the name, decides: the second run's profile came from
     * [ProfileSource.COMMAND_OPTION]. A `--name` equal to the startup profile asks for no run, unless a
     * profile file its resolution depends on cannot be read: the second run, which names the profile
     * itself, does not read that file.
     */
    private fun requestedRestart(): Boolean {
        val requested = name
        return when {
            requested == null -> false
            !ProfileName.isValid(requested) -> refuseInvalidName(requested)
            context.isInteractive || context.activeProfile.source == ProfileSource.COMMAND_OPTION -> false
            // The startup profile is the one asked for and its files read: another run would change nothing.
            requested == context.profile && activeResolutionReadable() -> false
            else -> {
                restart.request(ActiveProfile(requested, ProfileSource.COMMAND_OPTION))
                true
            }
        }
    }

    /** Fails setup when `--name` breaks the profile name rule. */
    private fun refuseInvalidName(requested: String): Nothing {
        val event = Event.Setup.SetupNameInvalid(requested)
        eventBus.emit(event)
        throw CommandFailedException(event.toDisplayString())
    }

    /**
     * Fails when `--name` is not the active profile (the REPL's profile is fixed), or when a profile
     * file that decides the active profile cannot be read, so setup never writes a profile the next
     * command would not use.
     */
    private fun requireResolvableName() {
        val requested = name
        if (requested != null && requested != context.profile) {
            val event = Event.Setup.SetupNameNotActive(requested, context.profile)
            eventBus.emit(event)
            throw CommandFailedException(event.toDisplayString())
        }
        unreadableProfileFile()?.let(eventBus::refuseUnreadableProfileFile)
    }

    /** Whether every profile file the active profile's resolution depends on can be read. */
    private fun activeResolutionReadable(): Boolean = unreadableProfileFile() == null

    /**
     * The first profile file that decides the active profile and cannot be read, or null. An unreadable
     * binding decides the profile only when nothing earlier named one.
     */
    private fun unreadableProfileFile(): ProfileSourceProblem? {
        val active = context.activeProfile
        val unreadableBinding = (binding.state().binding as? Binding.Unreadable)?.takeIf { active.source >= ProfileSource.WORKSPACE }
        return unreadableBinding?.problem ?: profileFiles.problem(active)
    }

    /**
     * Tells the user how to make the profile the default, when it is not the account default. A
     * `default-profile` that cannot be read names no default, so the hint prints: `profile use --global`
     * is what repairs it.
     */
    private fun printNextStep() {
        val default =
            when (val stored = accountDefault.read()) {
                is StoredProfileName.Found -> stored.name
                StoredProfileName.Absent -> Constants.ConfigPaths.BUILT_IN_PROFILE
                is StoredProfileName.Unreadable -> null
            }
        if (context.profile != default) {
            println("Run 'easy-db-lab profile use --global ${context.profile}' to make it the default.")
        }
    }

    /** The destination of a new profile: the only enabled one, or the one the user names. */
    private fun pick(): TargetPlugin {
        val enabled = previews.enabled()
        return when (enabled.size) {
            0 -> refuseNoDestination()
            1 -> enabled.single()
            else -> ask(enabled)
        }
    }

    /** Fails setup when every destination is a preview the gate does not name. */
    private fun refuseNoDestination(): Nothing {
        val event = Event.Setup.NoDestinationEnabled(Constants.Environment.PREVIEW_DESTINATIONS, plugins.all.map { it.type })
        eventBus.emit(event)
        throw CommandFailedException(event.toDisplayString())
    }

    private fun ask(enabled: List<TargetPlugin>): TargetPlugin {
        val default = enabled.firstOrNull { it.complete } ?: enabled.first()
        val choices = enabled.joinToString(", ") { "${it.type} = ${it.displayName}${if (it.complete) "" else " (preview)"}" }
        return prompts.askUntilValid("Which destination? ($choices)", default.type) { answer ->
            val type = answer.trim()
            when (val plugin = if (type.isEmpty()) default else enabled.firstOrNull { it.type == type }) {
                null -> SetupPrompts.Answer.Rejected("the destinations are ${enabled.joinToString(", ") { it.type }}")
                else -> SetupPrompts.Answer.Accepted(plugin)
            }
        }
    }

    /**
     * Runs [plugin]'s flow in its own setup application, which is closed after the flow returns or
     * fails. For a [picked] destination the flow's welcome prints first, then the destination line.
     */
    private fun run(
        plugin: TargetPlugin,
        saved: SavedSetup?,
        picked: Boolean,
        replaced: SavedSetup? = null,
    ) {
        val root = getKoin()
        val app = build(plugin, root)
        try {
            when (val found = SetupFlowLookup.find(plugin.type, app.koin, root)) {
                is SetupFlowLookup.Result.Found -> {
                    if (picked) {
                        found.flow.welcome()
                        eventBus.emit(Event.Setup.DestinationSelected(plugin.displayName))
                    } else if (shared.asksEmail(saved)) {
                        // The welcome comes before the first question; a saved profile with no email asks the email first.
                        found.flow.welcome()
                    }
                    val email = shared.email(saved)
                    found.flow.run(DestinationSetup(email, saved, replaced))
                    if (plugin.isVm) shared.vmSettings(saved, startedAgain = replaced != null)
                    eventBus.emit(Event.Setup.SetupComplete)
                }
                is SetupFlowLookup.Result.Unavailable -> refuseNoFlow(plugin, found.reason)
            }
        } finally {
            app.close()
        }
    }

    /** Fails setup when [plugin] has no single flow to run. */
    private fun refuseNoFlow(
        plugin: TargetPlugin,
        reason: String,
    ): Nothing {
        val event = Event.Setup.SetupFlowUnavailable(plugin.displayName, reason)
        eventBus.emit(event)
        throw CommandFailedException(event.toDisplayString())
    }

    /** [plugin]'s setup application; a setup module that binds a bridged type is reported and fails setup. */
    private fun build(
        plugin: TargetPlugin,
        root: Koin,
    ): KoinApplication =
        try {
            setupApplication(plugin, root)
        } catch (e: DefinitionOverrideException) {
            val reason = e.message.orEmpty()
            eventBus.emit(Event.Setup.SetupModuleConflict(plugin.displayName, reason))
            throw CommandFailedException("The ${plugin.displayName} setup module binds a type the setup bridge provides: $reason", e)
        }

    private companion object {
        /** What `--overwrite` says before it asks. */
        const val START_AGAIN_WARNING =
            "Changing the destination or the region of this profile makes every command, `down` included, " +
                "refuse to run in a workspace bound to it. Starting again also creates a new key pair, which replaces " +
                "secret.pem, and running clusters become unreachable. The account bucket stays when the account and " +
                "the region are the same; when either changes, a new bucket is created and the profile no longer " +
                "reaches the old bucket or its data. Saved AxonOps and Tailscale values are not kept unless you enter them " +
                "again. Tear down this profile's clusters first."
    }
}
