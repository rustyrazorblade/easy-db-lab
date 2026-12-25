package com.rustyrazorblade.easydblab.commands

import picocli.CommandLine

/**
 * The step both execution strategies (the CLI's in `CommandLineParser` and [ReplExecutionStrategy])
 * run on a parsed line before they run any command, so the CLI and the REPL treat a line the same.
 *
 * Help or version asked of any level of the line, the root included, is printed for the first
 * level that asked, and nothing runs: `kit install --help clickhouse` prints the help of
 * `kit install`, and `kit uninstall --help` in the REPL prints help instead of uninstalling. Then
 * an option given to a command group ahead of one of its subcommands is refused
 * ([DroppedParentOptions]).
 */
object ParsedLineGate {
    /**
     * Returns the exit code when the line asked for help or version and it was printed, or null
     * when the line's command should run. Throws a [CommandLine.ParameterException] when a group
     * option would be dropped.
     */
    fun check(parseResult: CommandLine.ParseResult): Int? {
        CommandLine.executeHelpRequest(parseResult)?.let { return it }
        DroppedParentOptions.refuse(parseResult)
        return null
    }
}
