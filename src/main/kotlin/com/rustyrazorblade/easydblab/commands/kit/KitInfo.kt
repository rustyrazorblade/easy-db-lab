package com.rustyrazorblade.easydblab.commands.kit

import com.rustyrazorblade.easydblab.commands.install.BaseInstallCommand
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.services.KitArgSpec
import com.rustyrazorblade.easydblab.services.KitCommandScanner
import com.rustyrazorblade.easydblab.services.KitCommandSpec
import com.rustyrazorblade.easydblab.services.KitConfig
import com.rustyrazorblade.easydblab.services.KitEndpoint
import com.rustyrazorblade.easydblab.services.KitEndpointAddresses
import org.koin.core.component.inject
import picocli.CommandLine.Command
import picocli.CommandLine.Parameters

/**
 * Shows detailed information about a kit: description, version, type,
 * configurable args, exposed endpoints, available lifecycle commands, and hooks.
 *
 * Analogous to `brew info` or `apt show` — lets users inspect a kit before installing.
 * Run inside a cluster workspace, each NodePort endpoint is resolved to its nodes' private IPs.
 * Uses println() directly because this is a read-only display command with no
 * associated domain events.
 */
@Command(
    name = "info",
    description = ["Show details about an available kit before installing"],
    mixinStandardHelpOptions = true,
)
class KitInfo : BaseInstallCommand() {
    private val scanner: KitCommandScanner by inject()

    @Parameters(
        index = "0",
        description = ["Name of the kit to inspect (e.g. clickhouse, presto)"],
    )
    lateinit var kitName: String

    override fun execute() {
        val source = resolver.resolve(kitName)
        val config =
            resolver.loadInstallConfig(source)
                ?: error("No kit.yaml found for '$kitName'")
        val templateFiles = resolver.listTemplateFiles(source).map { it.name }
        val annotatedCommands = scanner.forKit(kitName).map { it.name to it.description }
        val hosts = if (clusterStateManager.exists()) clusterState.hosts else emptyMap()
        println(buildInfoText(config, templateFiles, annotatedCommands, hosts, instanceName = kitName))
    }

    companion object {
        private val phaseDescriptions =
            mapOf(
                "start" to "Start the workload",
                "stop" to "Stop the workload",
                "backup" to "Back up workload data",
                "restore" to "Restore workload data",
                "uninstall" to "Uninstall the kit and remove all resources",
                "status" to "Show running state and connection endpoints",
            )

        /**
         * Builds the sorted list of (name, description) pairs for all commands available
         * in this kit — both script-based lifecycle commands and @KitCommand Kotlin commands.
         *
         * Exposed for testing so ordering assertions can target the data directly rather
         * than parsing rendered output.
         */
        fun buildCommandList(
            config: KitConfig,
            scriptCommandNames: Set<String>,
            annotatedCommands: List<Pair<String, String>>,
        ): List<Pair<String, String>> {
            val result = mutableListOf<Pair<String, String>>()

            // Known lifecycle phases from config declarations or bin scripts, in this order
            val declaredSteps =
                listOf(
                    "start" to config.start,
                    "stop" to config.stop,
                    "backup" to config.backup,
                    "restore" to config.restore,
                    "uninstall" to config.uninstall,
                )
            for ((phase, steps) in declaredSteps) {
                if (steps.isNotEmpty() || phase in scriptCommandNames) result.add(phase to (phaseDescriptions[phase] ?: "(script)"))
            }
            // status is provided by the kit runner for every installed kit
            result.add("status" to (phaseDescriptions["status"] ?: "(script)"))

            // Remaining script commands not covered by the known phases above
            val covered = result.map { it.first }.toSet()
            scriptCommandNames
                .filter { it !in covered }
                .forEach { result.add(it to "(script)") }

            // Kotlin commands contributed via @KitCommand
            result.addAll(annotatedCommands)

            // Commands derived from kit.yaml capabilities (e.g. sql)
            config.capabilities
                .mapNotNull { it.commandEntry(config.name) }
                .forEach { result.add(it) }

            return result.sortedBy { it.first }
        }

        /**
         * Builds the human-readable info text for a kit. Extracted for testability. The commands
         * and the `status` pointer use [instanceName], the name the user typed, which a kit
         * instance may hold instead of [KitConfig.name].
         */
        fun buildInfoText(
            config: KitConfig,
            templateFiles: List<String>,
            annotatedCommands: List<Pair<String, String>> = emptyList(),
            hosts: Map<ServerType, List<ClusterHost>> = emptyMap(),
            instanceName: String = config.name,
        ): String {
            val scriptCommandNames =
                templateFiles
                    .filter { it.startsWith("bin/") }
                    .map {
                        it
                            .removePrefix("bin/")
                            .removeSuffix(".sh.template")
                            .removeSuffix(".template")
                            .removeSuffix(".sh")
                    }.toSet()

            val commands = buildCommandList(config, scriptCommandNames, annotatedCommands)

            return buildString {
                append(config.name)
                if (config.version.isNotEmpty()) append(" (${config.version})")
                val typeName = config.type?.name?.lowercase() ?: ""
                if (typeName.isNotEmpty()) append("  [$typeName]")
                appendLine()
                if (config.description.isNotEmpty()) {
                    appendLine("  ${config.description}")
                }
                if (config.args.isNotEmpty()) {
                    appendLine()
                    appendLine("Args:")
                    appendArgs(config.args)
                }
                appendCommandArgs(config.commands)
                if (config.endpoints.isNotEmpty()) {
                    appendLine()
                    appendLine("Endpoints:")
                    appendEndpoints(instanceName, config.endpoints, hosts)
                }
                val capabilityTypes = config.capabilities.map { it.type }.filter { it.isNotBlank() }
                if (capabilityTypes.isNotEmpty()) {
                    appendLine()
                    appendLine("Capabilities:")
                    capabilityTypes.forEach { appendLine("  $it") }
                }
                if (commands.isNotEmpty()) {
                    appendLine()
                    appendLine("Commands:")
                    appendCommands(instanceName, commands)
                }
                val startHook = config.hooks?.postWorkloadStart?.script
                val stopHook = config.hooks?.postWorkloadStop?.script
                if (startHook != null || stopHook != null) {
                    appendLine()
                    appendLine("Hooks:")
                    startHook?.let { appendLine("  post-workload-start: $it") }
                    stopHook?.let { appendLine("  post-workload-stop:  $it") }
                }
            }.trimEnd()
        }

        private fun StringBuilder.appendArgs(
            args: List<KitArgSpec>,
            indent: String = "  ",
        ) {
            val flagWidth = args.maxOf { "${it.flag} ${it.type.name}".length }
            val variableWidth = args.maxOf { it.variable.length }
            for (arg in args) {
                val flagCol = "${arg.flag} ${arg.type.name}".padEnd(flagWidth)
                val detail =
                    buildString {
                        append(arg.description)
                        if (arg.default.isNotEmpty()) append("  (default: ${arg.default})")
                        if (arg.required) append("  [required]")
                        if (arg.repeatable) append("  [repeatable]")
                    }
                appendLine("$indent$flagCol  ${arg.variable.padEnd(variableWidth)}  $detail")
            }
        }

        /** Lists the args of each command that declares any, grouped under the command name. */
        private fun StringBuilder.appendCommandArgs(commands: Map<String, KitCommandSpec>) {
            val withArgs = commands.filterValues { it.args.isNotEmpty() }.toSortedMap()
            if (withArgs.isEmpty()) return
            appendLine()
            appendLine("Command args:")
            for ((name, spec) in withArgs) {
                appendLine("  $name:")
                appendArgs(spec.args, indent = "    ")
            }
        }

        /**
         * Lists each NodePort endpoint once per host of its node type, at the host's private IP.
         * With no such host in [hosts] (no cluster yet, or none of that node type) the
         * endpoint is listed by its bare port. An endpoint with a `pod-selector` answers only on
         * the node that runs its pod. `kit info` reads no cluster API and the kit may not run
         * yet, so that endpoint is listed by its bare port with a pointer to `<kit> status`,
         * never at a node that may not serve it.
         */
        private fun StringBuilder.appendEndpoints(
            kitName: String,
            endpoints: List<KitEndpoint>,
            hosts: Map<ServerType, List<ClusterHost>>,
        ) {
            val nameWidth = endpoints.maxOf { it.name.length }
            val nodeTypeWidth = endpoints.maxOf { it.nodeType.length }
            for (ep in endpoints) {
                val type = ep.type.name.lowercase()
                if (ep.servedByOnePod) {
                    appendLine(
                        "  ${ep.name.padEnd(nameWidth)}  ${ep.nodeType.padEnd(nodeTypeWidth)}  :${ep.port}  $type" +
                            "  (on the node that runs its pod; see '$kitName status')",
                    )
                    continue
                }
                val addresses =
                    KitEndpointAddresses
                        .privateIps(ep.nodeType, hosts)
                        .map { ep.formatUrl(it) }
                        .ifEmpty { listOf(":${ep.port}") }
                for (address in addresses) {
                    appendLine("  ${ep.name.padEnd(nameWidth)}  ${ep.nodeType.padEnd(nodeTypeWidth)}  $address  $type")
                }
            }
        }

        private fun StringBuilder.appendCommands(
            kitName: String,
            commands: List<Pair<String, String>>,
        ) {
            val cmdWidth = commands.maxOf { "$kitName ${it.first}".length }
            for ((cmd, desc) in commands) {
                val invocation = "$kitName $cmd"
                appendLine("  ${invocation.padEnd(cmdWidth)}  $desc")
            }
        }
    }
}
