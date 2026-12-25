package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.commands.BuildBaseImage
import com.rustyrazorblade.easydblab.commands.BuildCassandraImage
import com.rustyrazorblade.easydblab.commands.BuildImage
import com.rustyrazorblade.easydblab.commands.Clean
import com.rustyrazorblade.easydblab.commands.Cleanup
import com.rustyrazorblade.easydblab.commands.Commands
import com.rustyrazorblade.easydblab.commands.ConfigureAWS
import com.rustyrazorblade.easydblab.commands.ConfigureAxonOps
import com.rustyrazorblade.easydblab.commands.Down
import com.rustyrazorblade.easydblab.commands.DroppedParentOptions
import com.rustyrazorblade.easydblab.commands.Help
import com.rustyrazorblade.easydblab.commands.Hosts
import com.rustyrazorblade.easydblab.commands.Init
import com.rustyrazorblade.easydblab.commands.Ip
import com.rustyrazorblade.easydblab.commands.KoinCommandFactory
import com.rustyrazorblade.easydblab.commands.PruneAMIs
import com.rustyrazorblade.easydblab.commands.Repl
import com.rustyrazorblade.easydblab.commands.Server
import com.rustyrazorblade.easydblab.commands.SetupInstance
import com.rustyrazorblade.easydblab.commands.ShowIamPolicies
import com.rustyrazorblade.easydblab.commands.StandardHelpOptions
import com.rustyrazorblade.easydblab.commands.Status
import com.rustyrazorblade.easydblab.commands.Up
import com.rustyrazorblade.easydblab.commands.UploadAuthorizedKeys
import com.rustyrazorblade.easydblab.commands.Version
import com.rustyrazorblade.easydblab.commands.aws.Aws
import com.rustyrazorblade.easydblab.commands.cassandra.Cassandra
import com.rustyrazorblade.easydblab.commands.exec.Exec
import com.rustyrazorblade.easydblab.commands.grafana.Grafana
import com.rustyrazorblade.easydblab.commands.ingress.Ingress
import com.rustyrazorblade.easydblab.commands.install.KitInstallCommandFactory
import com.rustyrazorblade.easydblab.commands.install.KitRunnerCommandFactory
import com.rustyrazorblade.easydblab.commands.kit.Kit
import com.rustyrazorblade.easydblab.commands.logs.Logs
import com.rustyrazorblade.easydblab.commands.metrics.Metrics
import com.rustyrazorblade.easydblab.commands.observability.Observability
import com.rustyrazorblade.easydblab.commands.opensearch.OpenSearch
import com.rustyrazorblade.easydblab.commands.platform.Platform
import com.rustyrazorblade.easydblab.commands.profile.Profile
import com.rustyrazorblade.easydblab.commands.report.Report
import com.rustyrazorblade.easydblab.commands.socks.Socks
import com.rustyrazorblade.easydblab.commands.spark.Spark
import com.rustyrazorblade.easydblab.commands.tailscale.Tailscale
import com.rustyrazorblade.easydblab.commands.tracing.Tracing
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.KitStore
import com.rustyrazorblade.easydblab.configuration.kitTemplateVariables
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.exceptions.ConfigurationException
import com.rustyrazorblade.easydblab.kernel.PicoCommand
import com.rustyrazorblade.easydblab.services.CommandExecutor
import com.rustyrazorblade.easydblab.services.CommandFailureReporter
import com.rustyrazorblade.easydblab.services.DefaultCommandExecutor
import com.rustyrazorblade.easydblab.services.HelpTopicService
import com.rustyrazorblade.easydblab.services.InstallTemplateResolver
import com.rustyrazorblade.easydblab.services.KitCommandScanner
import com.rustyrazorblade.easydblab.services.ScannedKitCommand
import com.rustyrazorblade.easydblab.services.WorkspaceKitScanner
import io.github.oshai.kotlinlogging.KotlinLogging
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.koin.core.component.inject
import picocli.CommandLine
import picocli.CommandLine.Command
import picocli.CommandLine.Model.CommandSpec
import picocli.CommandLine.Spec
import java.io.File
import java.io.IOException
import kotlin.system.exitProcess

/**
 * Root command for easy-db-lab CLI.
 * Declaratively registers all top-level commands and parent command groups.
 */
@Command(
    name = "easy-db-lab",
    description = ["Tool to create Cassandra lab environments in AWS"],
    mixinStandardHelpOptions = true,
    subcommands = [
        // Top-level commands
        Commands::class,
        Version::class,
        Help::class,
        Clean::class,
        Down::class,
        Ip::class,
        Hosts::class,
        Status::class,
        Exec::class,
        ConfigureAxonOps::class,
        UploadAuthorizedKeys::class,
        ShowIamPolicies::class,
        ConfigureAWS::class,
        PruneAMIs::class,
        BuildBaseImage::class,
        BuildCassandraImage::class,
        BuildImage::class,
        Init::class,
        SetupInstance::class,
        Up::class,
        Socks::class,
        Ingress::class,
        Repl::class,
        Server::class,
        // Parent command groups
        Spark::class,
        Grafana::class,
        Observability::class,
        Cassandra::class,
        OpenSearch::class,
        Aws::class,
        Logs::class,
        Tracing::class,
        Metrics::class,
        Report::class,
        Tailscale::class,
        Platform::class,
        Kit::class,
        Profile::class,
        Cleanup::class,
    ],
)
class EasyDBLabCommand : Runnable {
    @Spec
    lateinit var spec: CommandSpec

    override fun run() {
        // Show help when no subcommand is provided
        spec.commandLine().usage(System.out)
    }
}

/**
 * What `easy-db-lab --version` prints: the same build number as the `version` command, taken from
 * the `easydblab.version` property the start script sets. Without a provider the mixin's
 * `--version` has nothing to print and exits 0 in silence; [CommandLineParser] sets it on every command.
 */
class EasyDbLabVersionProvider : CommandLine.IVersionProvider {
    override fun getVersion(): Array<String> = arrayOf(Context.buildVersion().toString())
}

/**
 * picocli's vararg `execute`, taking the arguments as an array, so the call does not spread it.
 * See the SpreadOperator rule in the root CLAUDE.md.
 */
private val executeArgv: (CommandLine, Array<out String>) -> Int = CommandLine::execute

/**
 * Command line parser using PicoCLI with Koin dependency injection.
 *
 * All commands are registered declaratively via @Command annotations.
 * KoinCommandFactory provides command instances with injected dependencies.
 */
class CommandLineParser : KoinComponent {
    private val eventBus: EventBus by inject()

    /**
     * The main PicoCLI CommandLine instance with all subcommands registered.
     *
     * `internal` rather than private so a test can inspect the registered tree directly. Help
     * output alone cannot tell a static command group from a kit runner that shadowed its name.
     */
    internal val commandLine: CommandLine =
        CommandLine(EasyDBLabCommand::class.java, KoinCommandFactory()).apply {
            // Set exception handler to ensure non-zero exit code on exceptions
            executionExceptionHandler =
                CommandLine.IExecutionExceptionHandler { ex, _, _ ->
                    // Reached only for commands that are not PicoCommands; the rest report in the executor.
                    if (ex is InterruptedException) {
                        Thread.currentThread().interrupt()
                    } else {
                        get<CommandFailureReporter>().report(ex)
                    }
                    Constants.ExitCodes.ERROR
                }

            // Intercept unmatched-argument errors to hint at uninstalled kits
            parameterExceptionHandler =
                UninstalledKitHintHandler(
                    resolver = get<InstallTemplateResolver>(),
                    delegate = parameterExceptionHandler,
                )

            // Set execution strategy to delegate to CommandExecutor for full lifecycle
            executionStrategy =
                CommandLine.IExecutionStrategy { parseResult ->
                    // Every subcommand level of the line (handles nested commands like "spark submit")
                    val subcommandLevels = generateSequence(parseResult.subcommand()) { it.subcommand() }.toList()
                    val currentParseResult = subcommandLevels.lastOrNull()

                    // Help asked of any subcommand level, such as `kit install --help clickhouse`, is
                    // printed for that level; nothing runs.
                    subcommandLevels.firstOrNull { it.isUsageHelpRequested }?.let {
                        it.commandSpec().commandLine().usage(System.out)
                        return@IExecutionStrategy 0
                    }
                    subcommandLevels.firstOrNull { it.isVersionHelpRequested }?.let {
                        it.commandSpec().commandLine().printVersionHelp(System.out)
                        return@IExecutionStrategy 0
                    }
                    DroppedParentOptions.refuse(parseResult)

                    // Execute PicoCommands through CommandExecutor for full lifecycle
                    // (requirements, execution, scheduled commands, backup)
                    if (currentParseResult != null) {
                        val cmd = currentParseResult.commandSpec().userObject()
                        if (cmd is PicoCommand) {
                            // Route ALL commands to CommandExecutor
                            // Profile check is handled by @RequireProfileSetup annotation in CommandExecutor
                            val executor = get<CommandExecutor>() as DefaultCommandExecutor
                            return@IExecutionStrategy executor.executeTopLevel(cmd)
                        }
                    }

                    // Fallback for non-PicoCommand (like root command help)
                    CommandLine.RunLast().execute(parseResult)
                }
        }

    /** Kit commands discovered via classpath scan, grouped by kit name. Evaluated once. */
    private val kitCommandsByKit: Map<String, List<ScannedKitCommand>> by lazy {
        get<KitCommandScanner>().findAll()
    }

    fun eval(input: Array<String>) {
        // Use PicoCLI for all command execution
        val exitCode = executeArgv(commandLine, input)

        // Show profile setup hint if no command was provided and profile not configured
        if (isHelpRequested(input)) {
            val profileStore: ProfileStore by inject()
            if (!profileStore.isSetup()) {
                eventBus.emit(Event.Command.ProfileNotConfigured)
            }
        }

        if (exitCode != 0) {
            exitProcess(exitCode)
        }
    }

    init {
        registerDynamicInstallSubcommands()
        registerDynamicKitSubcommands()
        applyHelpOptionsToAll(commandLine)
        wireHelpFooters()
    }

    private fun applyHelpOptionsToAll(cl: CommandLine) {
        StandardHelpOptions.apply(cl.commandSpec)
        // The mixin's -V/--version prints what the command's own spec holds, which is nothing for
        // a subcommand, so every command gets the root's version provider.
        cl.commandSpec.versionProvider(EasyDbLabVersionProvider())
        cl.subcommands.values.forEach { applyHelpOptionsToAll(it) }
    }

    /**
     * Wires help topic footers to command usage output.
     *
     * The root usage carries a generic footer directing users to run `help` for task guides.
     * Each subcommand that maps to a topic (by name) carries a footer naming the related
     * `help <topic>`. The footer text is generated from the discovered topic set, not a
     * hardcoded list, so adding a topic file keeps the pointers automatically in sync.
     */
    private fun wireHelpFooters() {
        val helpTopicService = get<HelpTopicService>()
        val topics = helpTopicService.findAll()
        val topicNames = topics.map { it.name }.toSet()

        // Add generic footer to root command
        val rootFooter = "Run 'easy-db-lab help' to list task-oriented guides."
        commandLine.commandSpec.usageMessage().footer(rootFooter)

        // Add per-command footers for commands that map to topics
        commandLine.subcommands.forEach { (name, subCmd) ->
            if (name in topicNames) {
                val footer = "See 'easy-db-lab help $name' for a task-oriented guide."
                subCmd.commandSpec.usageMessage().footer(footer)
            }
        }
    }

    /**
     * Determines if the input represents a help request (no command or explicit help flag).
     */
    private fun isHelpRequested(input: Array<String>): Boolean = input.isEmpty() || input.singleOrNull() in listOf("--help", "-h")

    /**
     * Scans all available install templates (classpath + profile dir) for kit.yaml files
     * and registers a dynamic PicoCLI subcommand under `install` for each one found.
     *
     * Cluster state is loaded to resolve `${VAR}` defaults; if state is unavailable the
     * raw `${VAR}` forms are kept as default text.
     */
    private fun registerDynamicInstallSubcommands() {
        val resolver = get<InstallTemplateResolver>()
        val templateVars =
            try {
                val state = get<ClusterStateManager>().load()
                kitTemplateVariables(
                    state = state,
                    workspace = get<Context>().workingDirectory,
                    kitName = "",
                    storageSize = "",
                    // The factory leaves STORE_* defaults for the command to resolve per instance.
                    kitStore = KitStore.NONE,
                ).toMap()
            } catch (e: IOException) {
                log.debug(e) { "Cluster state unavailable during install subcommand registration; using raw defaults" }
                emptyMap()
            } catch (e: IllegalStateException) {
                log.debug(e) { "Cluster state invalid during install subcommand registration; using raw defaults" }
                emptyMap()
            } catch (e: IllegalArgumentException) {
                log.debug(e) { "Cluster state unreadable during install subcommand registration; using raw defaults" }
                emptyMap()
            }

        val factory = KitInstallCommandFactory(templateVars)
        val kitCL = commandLine.getSubcommands()["kit"] ?: return
        val installCL = kitCL.getSubcommands()["install"] ?: return

        for (name in resolver.listAvailableTemplates()) {
            if (name !in installCL.subcommands.keys) {
                buildInstallSubcommand(resolver, factory, name)?.let { installCL.addSubcommand(name, it) }
            }
        }
    }

    /**
     * Builds the `kit install` subcommand for the kit template [name], or returns null when the
     * template vanished before it could be resolved or its `kit.yaml` cannot be loaded.
     */
    private fun buildInstallSubcommand(
        resolver: InstallTemplateResolver,
        factory: KitInstallCommandFactory,
        name: String,
    ): CommandLine? {
        val source =
            try {
                resolver.resolve(name)
            } catch (e: IllegalArgumentException) {
                log.debug(e) { "Kit template $name vanished before it could be resolved" }
                return null
            }
        // One bad kit.yaml must not stop the CLI: every command, `kit source remove` included,
        // builds this tree. Skip the kit and say which file failed.
        return reportingKitLoadFailure(name, kitFileOf(source)) {
            resolver.loadInstallConfig(source)?.let { factory.build(it, source) }
        }
    }

    /**
     * Runs [load] for the kit [kitName] and returns its result, or null after emitting
     * [Event.Kit.LoadFailed] naming [kitFile] when the kit cannot be loaded.
     *
     * Only the failures a broken kit produces are handled: an invalid `kit.yaml`, a picocli spec
     * that cannot be built from it, a bad value inside it, and an unreadable file. Any other
     * exception is a bug in the tool and propagates.
     */
    private fun <T : Any> reportingKitLoadFailure(
        kitName: String,
        kitFile: String,
        load: () -> T?,
    ): T? {
        val failure =
            try {
                return load()
            } catch (e: ConfigurationException) {
                e
            } catch (e: CommandLine.InitializationException) {
                e
            } catch (e: IllegalArgumentException) {
                e
            } catch (e: IllegalStateException) {
                e
            } catch (e: IOException) {
                e
            }
        eventBus.emit(Event.Kit.LoadFailed(kitName, kitFile, failure.message ?: failure.javaClass.simpleName))
        return null
    }

    private fun kitFileOf(source: InstallTemplateResolver.TemplateSource): String =
        when (source) {
            is InstallTemplateResolver.TemplateSource.Directory -> File(source.dir, Constants.Kit.CONFIG_FILE).path
            is InstallTemplateResolver.TemplateSource.Builtin -> "built-in kit ${source.name}"
        }

    /**
     * Registers a top-level PicoCLI subcommand for every installed kit directory found by
     * [WorkspaceKitScanner]. A directory qualifies only when it contains a `kit.yaml`; a `bin/`
     * directory alone does not, because source checkouts and virtualenvs have one too.
     *
     * For example, `<cwd>/clickhouse/kit.yaml` alongside `<cwd>/clickhouse/bin/start.sh` →
     * `easy-db-lab clickhouse start`.
     */
    private fun registerDynamicKitSubcommands() {
        val factory = KitRunnerCommandFactory()

        get<WorkspaceKitScanner>()
            .discover()
            .forEach { kitDir ->
                val kitName = kitDir.name
                if (kitName in commandLine.subcommands.keys) return@forEach

                val kitGroup =
                    reportingKitLoadFailure(kitName, File(kitDir, Constants.Kit.CONFIG_FILE).path) {
                        factory.buildKitGroup(kitName, kitDir).also { group ->
                            kitCommandsByKit[kitName]?.forEach { scanned ->
                                group.addSubcommand(scanned.name, CommandLine(scanned.cls, KoinCommandFactory()))
                            }
                        }
                    } ?: return@forEach
                commandLine.addSubcommand(kitName, kitGroup)
            }
    }

    companion object {
        private val log = KotlinLogging.logger {}
    }
}

/**
 * PicoCLI parameter exception handler that prints a targeted "not installed" hint when the
 * user types a top-level argument that matches an installable kit template name.
 *
 * Falls through to [delegate] for all other parse errors. Listing the templates cannot fail the
 * parse error's report: [InstallTemplateResolver.listAvailableTemplates] only lists directories, and
 * the kit sources file it reads falls back to an empty list when it cannot be read.
 */
internal class UninstalledKitHintHandler(
    private val resolver: InstallTemplateResolver,
    private val delegate: CommandLine.IParameterExceptionHandler,
) : CommandLine.IParameterExceptionHandler {
    override fun handleParseException(
        ex: CommandLine.ParameterException,
        args: Array<String>,
    ): Int {
        val firstToken = (ex as? CommandLine.UnmatchedArgumentException)?.unmatched?.firstOrNull()
        if (firstToken != null && firstToken in resolver.listAvailableTemplates()) {
            ex.commandLine.err.println("$firstToken is not installed. Run: easy-db-lab kit install $firstToken")
            return 2
        }
        return delegate.handleParseException(ex, args)
    }
}
