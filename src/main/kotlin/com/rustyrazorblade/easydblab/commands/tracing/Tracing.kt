package com.rustyrazorblade.easydblab.commands.tracing

import picocli.CommandLine.Command
import picocli.CommandLine.Model.CommandSpec
import picocli.CommandLine.Spec

/**
 * Parent command for reading this cluster's traces from Tempo on the control node.
 *
 * Every subcommand is a read-only display command: it prints with `println`, emits no event, and
 * scopes the query it builds to the current cluster, because clusters in one tenant share Tempo's
 * store.
 *
 * Available sub-commands:
 * - search: find traces by service and filters, or by a raw query
 * - services: list the services that sent spans, with their busiest operations
 * - aggregate: summarize a service's spans by operation or another label: rate, errors, percentiles
 * - get: print one trace by ID as a folded span tree
 */
@Command(
    name = "tracing",
    description = ["Search and read this cluster's traces in Tempo"],
    mixinStandardHelpOptions = true,
    subcommands = [
        TracingSearch::class,
        TracingServices::class,
        TracingAggregate::class,
        TracingGet::class,
    ],
)
class Tracing : Runnable {
    @Spec
    lateinit var spec: CommandSpec

    override fun run() {
        spec.commandLine().usage(System.out)
    }
}
