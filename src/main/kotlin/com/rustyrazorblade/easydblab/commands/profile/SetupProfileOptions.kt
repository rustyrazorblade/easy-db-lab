package com.rustyrazorblade.easydblab.commands.profile

import com.rustyrazorblade.easydblab.common.StartupInputs
import com.rustyrazorblade.easydblab.common.StartupProfile
import picocli.CommandLine
import picocli.CommandLine.Command
import picocli.CommandLine.Mixin
import picocli.CommandLine.Option

/**
 * The options of `profile setup` that decide which profile the process uses: today `--name`.
 *
 * `SetupProfile` declares it as a mixin, and `Main` reads it with [nameIn] before the Koin graph is
 * built, because the graph is built over the active profile. The option therefore has one
 * definition for both reads.
 */
class SetupProfileOptions {
    /** The profile to set up, or null for the profile the other sources name. */
    @Option(
        names = ["--name"],
        description = ["The profile to set up (letters, digits, '_' and '-'); it does not change the default profile"],
    )
    var name: String? = null

    /** A command that holds only the mixin, for the read before Koin starts. */
    @Command(name = SUBCOMMAND)
    private class Holder {
        @Mixin
        val options = SetupProfileOptions()
    }

    companion object {
        private const val GROUP = "profile"
        private const val SUBCOMMAND = "setup"
        private const val COMMAND_WORDS = 2

        /** picocli's `parseArgs`, taken by reference so the array reaches it with no spread copy. */
        private val parseArgv: (CommandLine, Array<out String>) -> CommandLine.ParseResult = CommandLine::parseArgs

        /**
         * The `--name` of `profile setup` in [arguments], or null when the command is another one, the
         * option is absent, or it cannot be parsed (the real parser then reports the error). Every
         * other option is left to the real parser. It reads `profile setup` only as the first two
         * words: the root command's only options are `--help` and `--version`, which run no command.
         * A new root option must update this read.
         */
        fun nameIn(arguments: Array<String>): String? {
            val isSetup = arguments.size >= COMMAND_WORDS && arguments[0] == GROUP && arguments[1] == SUBCOMMAND
            if (!isSetup) return null
            val holder = Holder()
            val commandLine = CommandLine(holder).setUnmatchedArgumentsAllowed(true)
            return try {
                parseArgv(commandLine, arguments.copyOfRange(COMMAND_WORDS, arguments.size))
                holder.options.name
            } catch (e: CommandLine.ParameterException) {
                null
            }
        }

        /** The process's profile, from the `--name` in [arguments] and [inputs]: the one join `Main` calls. */
        fun startupProfile(
            arguments: Array<String>,
            inputs: StartupInputs,
        ): StartupProfile = StartupProfile.resolve(nameIn(arguments), inputs)
    }
}
