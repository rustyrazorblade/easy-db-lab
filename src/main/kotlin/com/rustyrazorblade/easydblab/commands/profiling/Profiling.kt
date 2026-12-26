package com.rustyrazorblade.easydblab.commands.profiling

import picocli.CommandLine.Command
import picocli.CommandLine.Model.CommandSpec
import picocli.CommandLine.Spec

/**
 * Parent command for reading this cluster's profiles from Pyroscope on the control node.
 *
 * Every subcommand is a read-only display command: it prints with `println`, emits no event, scopes
 * the selector it builds to the current cluster (clusters in one tenant share Pyroscope's store),
 * and reads only Pyroscope's query API, never the profiler's output on the nodes. Starting and
 * stopping async-profiler is `cassandra profile`, not this group.
 *
 * Available sub-commands:
 * - services: list the services that sent profiles, with their hosts, profilers and types
 */
@Command(
    name = "profiling",
    description = ["Read this cluster's profiles in Pyroscope"],
    mixinStandardHelpOptions = true,
    subcommands = [
        ProfilingServices::class,
    ],
)
class Profiling : Runnable {
    @Spec
    lateinit var spec: CommandSpec

    /** Prints the group's usage: the group itself reads nothing. */
    override fun run() {
        print(spec.commandLine().usageMessage)
    }
}
