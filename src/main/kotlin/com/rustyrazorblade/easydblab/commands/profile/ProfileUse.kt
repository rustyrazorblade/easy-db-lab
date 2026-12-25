package com.rustyrazorblade.easydblab.commands.profile

import com.rustyrazorblade.easydblab.annotations.TargetLess
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.common.AccountDefaultProfile
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.common.StoredProfileName
import com.rustyrazorblade.easydblab.common.WorkspaceLocalStateFile
import com.rustyrazorblade.easydblab.configuration.profile.SavedProfiles
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import org.koin.core.component.inject
import picocli.CommandLine.Command
import picocli.CommandLine.Parameters

/**
 * Makes a saved profile the account default: writes its name to `default-profile` in the user
 * directory, which every later command reads when nothing earlier names a profile.
 *
 * It refuses a name that is not a saved profile ([SavedProfiles]) and writes nothing. After the
 * write it says what still overrides the default: `EASY_DB_LAB_PROFILE`, this workspace's
 * `state.local.json` (read now; one that cannot be read is named, with its remedy), and in the REPL
 * the profile the REPL keeps until it restarts.
 *
 * It is target-less and reads no profile file before it runs, so it repairs a `default-profile` that
 * cannot be read.
 */
@TargetLess
@Command(
    name = "use",
    description = ["Make a saved profile the default profile"],
    mixinStandardHelpOptions = true,
)
class ProfileUse : PicoBaseCommand() {
    private val savedProfiles: SavedProfiles by inject()
    private val accountDefault: AccountDefaultProfile by inject()
    private val localState: WorkspaceLocalStateFile by inject()
    private val environment: ProcessEnvironment by inject()

    @Parameters(index = "0", paramLabel = "<name>", description = ["The saved profile to make the default"])
    lateinit var name: String

    override fun execute() {
        val saved = savedProfiles.names()
        if (name !in saved) {
            val refused = Event.Setup.ProfileUseRefused(name, saved)
            eventBus.emit(refused)
            throw CommandFailedException(refused.toDisplayString())
        }
        accountDefault.write(name)
        val (workspaceProfile, unreadableWorkspaceFile) = workspaceFacts()
        eventBus.emit(
            Event.Setup.DefaultProfileSet(
                profile = name,
                environmentOverride = environment[Constants.Environment.PROFILE]?.takeIf { it.isNotEmpty() && it != name },
                workspaceProfile = workspaceProfile?.takeIf { it != name },
                replProfile = context.profile.takeIf { context.isInteractive && it != name },
                unreadableWorkspaceFile = unreadableWorkspaceFile,
            ),
        )
    }

    /** What this workspace's `state.local.json` holds now: the profile it names, or the file it cannot read. */
    private fun workspaceFacts(): Pair<String?, Event.Setup.UnreadableProfileFile?> =
        when (val stored = localState.read()) {
            is StoredProfileName.Found -> stored.name to null
            StoredProfileName.Absent -> null to null
            is StoredProfileName.Unreadable -> null to Event.Setup.UnreadableProfileFile(stored.file.absolutePath, stored.reason)
        }
}
