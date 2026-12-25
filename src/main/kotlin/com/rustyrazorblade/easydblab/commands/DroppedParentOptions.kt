package com.rustyrazorblade.easydblab.commands

import picocli.CommandLine

/**
 * Refuses an option that a command line gives to a command group when picocli then runs one of
 * the group's subcommands.
 *
 * picocli runs only the deepest command of a line, and no subcommand reads its parent's options,
 * so such a value is dropped with no error: `kit install --kit x clickhouse` installs clickhouse
 * and ignores `--kit x`. Both execution strategies call [refuse], through [ParsedLineGate], before they run anything, so the
 * line fails as a usage error, with the usage of the command that owns the option, before the
 * command lifecycle, its preflight, or any write.
 */
object DroppedParentOptions {
    /**
     * Throws a [CommandLine.ParameterException] on the first command in [parseResult] that has
     * a matched option and a subcommand after it. [ParsedLineGate] prints help asked of any level
     * before this check, so a help option never reaches it.
     */
    fun refuse(parseResult: CommandLine.ParseResult) {
        var level = parseResult
        while (true) {
            val subcommand = level.subcommand() ?: return
            val dropped = level.matchedOptions().map { it.longestName() }
            if (dropped.isNotEmpty()) {
                val owner = level.commandSpec()
                val those = if (dropped.size == 1) "that option is" else "those options are"
                throw CommandLine.ParameterException(
                    owner.commandLine(),
                    "'${subcommand.commandSpec().qualifiedName()}' does not use ${dropped.joinToString(", ")}: " +
                        "$those given to '${owner.qualifiedName()}'. Give each option after the command it belongs to.",
                )
            }
            level = subcommand
        }
    }
}
