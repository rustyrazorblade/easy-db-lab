package com.rustyrazorblade.easydblab.commands.profile

import com.rustyrazorblade.easydblab.annotations.TargetLess
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.common.AccountDefaultProfile
import com.rustyrazorblade.easydblab.configuration.profile.SavedProfiles
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.services.WorkspaceBinding
import org.koin.core.component.inject
import picocli.CommandLine.Command
import picocli.CommandLine.Option
import picocli.CommandLine.Parameters

/**
 * Chooses a saved profile: by default for this directory, with `--global` for every directory.
 *
 * Without `--global` it binds an unbound directory to the profile (`state.local.json`), which only
 * `clean` removes. A directory bound to another profile, one whose binding cannot be read, and one
 * that holds a `state.json` with no binding each refuse, and nothing is written ([WorkspaceBinding]).
 * A directory already bound to the profile is left as it is.
 *
 * With `--global` it writes the name to `default-profile` in the user directory, which every later
 * command reads when nothing earlier names a profile, and never binds a directory.
 *
 * Both refuse a name that is not a saved profile ([SavedProfiles]) and write nothing. It is
 * target-less, so it repairs a `default-profile` that cannot be read.
 */
@TargetLess
@Command(
    name = "use",
    description = ["Bind this directory to a saved profile, or with --global make it the default for every directory"],
    mixinStandardHelpOptions = true,
)
class ProfileUse : PicoBaseCommand() {
    private val savedProfiles: SavedProfiles by inject()
    private val accountDefault: AccountDefaultProfile by inject()
    private val binding: WorkspaceBinding by inject()

    @Parameters(index = "0", paramLabel = "<name>", description = ["The saved profile to use"])
    lateinit var name: String

    @Option(
        names = ["--global", "--default"],
        description = ["Make the profile the default for every directory, instead of binding this one"],
    )
    var global: Boolean = false

    override fun execute() {
        val saved = savedProfiles.names()
        if (name !in saved) {
            val refused = Event.Setup.ProfileUseRefused(name, saved)
            eventBus.emit(refused)
            throw CommandFailedException(refused.toDisplayString())
        }
        when {
            global -> {
                accountDefault.write(name)
                eventBus.emit(Event.Setup.DefaultProfileSet(name))
            }
            !binding.bind(name, null) -> println("${binding.directory.absolutePath} is already bound to profile '$name'.")
        }
    }
}
