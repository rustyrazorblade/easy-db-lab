package com.rustyrazorblade.easydblab.commands.install

import com.rustyrazorblade.easydblab.annotations.RequiresProxy
import com.rustyrazorblade.easydblab.commands.requireKitName
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.deleteWithoutFollowingLinks
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.kitTemplateVariables
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.services.ExtensionRegistry
import com.rustyrazorblade.easydblab.services.ExtensionResolver
import com.rustyrazorblade.easydblab.services.InstallTemplateResolver
import com.rustyrazorblade.easydblab.services.KitConfig
import com.rustyrazorblade.easydblab.services.KitType
import com.rustyrazorblade.easydblab.services.StepExecutionContext
import com.rustyrazorblade.easydblab.services.WorkloadStepExecutor
import com.rustyrazorblade.easydblab.services.installConfigYaml
import io.github.oshai.kotlinlogging.KotlinLogging
import org.koin.core.component.inject
import picocli.CommandLine.Model.CommandSpec
import java.io.File

private val log = KotlinLogging.logger {}

/**
 * Dynamically-created install subcommand backed by a kit.yaml kit descriptor.
 *
 * Instances are built by [KitInstallCommandFactory] and registered as PicoCLI subcommands
 * of the `install` parent command at startup. Options are wired via PicoCLI's programmatic
 * [OptionSpec][picocli.CommandLine.Model.OptionSpec] API; values land in [argValues] via ISetter
 * callbacks before [execute] is called.
 */
@RequiresProxy
class KitInstallCommand(
    private val config: KitConfig,
    private val source: InstallTemplateResolver.TemplateSource,
) : BaseInstallCommand() {
    private val workloadStepExecutor: WorkloadStepExecutor by inject()

    internal val argValues: MutableMap<String, String> = mutableMapOf()
    internal var force: Boolean = false

    /**
     * This command's picocli spec, set by [KitInstallCommandFactory]; its parent is `kit install`.
     * A command built without the factory has no parent, so no parent options to refuse.
     */
    internal var spec: CommandSpec? = null

    /**
     * Resolved defaults (variable → value+suffix) set by [KitInstallCommandFactory].
     * Applied to [argValues] for options the user did not explicitly provide, since PicoCLI
     * does not invoke the ISetter for default values in the programmatic API.
     */
    internal val resolvedDefaults: MutableMap<String, String> = mutableMapOf()

    /** Non-zero when [execute] refused the install after reporting why through an error event. */
    private var exitCode: Int = 0

    override fun call(): Int {
        val lifecycleExit = super.call()
        return if (lifecycleExit != 0) lifecycleExit else exitCode
    }

    /**
     * Completes [argValues] after parsing: each arg the user did not give gets its resolved
     * default, including a `${...}` one picocli was never handed, and every arg still unset gets
     * the empty string.
     */
    internal fun applyArgDefaults() {
        for ((variable, default) in resolvedDefaults) {
            argValues.putIfAbsent(variable, default)
        }
        // After the defaults, so an unresolved ${VAR} default (never handed to picocli) is kept.
        // Recording "" for the rest means an exported shell variable of the same name cannot
        // reach a kit process in its place.
        for (arg in config.args) {
            argValues.putIfAbsent(arg.variable, "")
        }
    }

    override fun execute() {
        requireNoParentOptions()
        if (requiredNodePoolIsMissing()) {
            exitCode = Constants.ExitCodes.ERROR
            return
        }

        applyArgDefaults()
        requireNamedKitValues()

        validateKitRefTarget()

        val instanceName = resolveInstanceName()

        if (config.collisionCheck.guards(Constants.Kit.PHASE_INSTALL) && !force) {
            val outputDir = context.workspaceFile(instanceName)
            if (outputDir.isDirectory && outputDir.listFiles().orEmpty().isNotEmpty()) {
                eventBus.emit(Event.Install.CollisionDetected(kit = instanceName, outputDir = outputDir.path))
                exitCode = Constants.ExitCodes.ERROR
                return
            }
        }

        resolveStoreDefaults(instanceName)
        val extensionVars = buildExtensionVars()
        val storageSize = argValues.remove("STORAGE_SIZE").orEmpty()
        renderAndWrite(
            source = source,
            kitName = instanceName,
            storageSize = storageSize,
            extraVars = extensionVars + argValues.toMap(),
        )

        if (config.install.isNotEmpty()) {
            val kitDir = context.workspaceFile(instanceName)
            val variables =
                kitTemplateVariables(
                    state = clusterState,
                    workspace = context.workingDirectory,
                    kitName = instanceName,
                    storageSize = storageSize,
                    kitStore = kitStore,
                ).toMap() + argValues

            // A failed step is reported by the step executor as a typed event; the install then
            // exits non-zero rather than rethrowing, which would print the failure a second time
            // as a raw exception.
            workloadStepExecutor
                .execute(
                    steps = config.install,
                    phase = Constants.Kit.PHASE_INSTALL,
                    context =
                        StepExecutionContext(
                            kitName = instanceName,
                            clusterState = clusterState,
                            variables = variables,
                            kitDir = kitDir,
                            workspaceDir = context.workingDirectory,
                        ),
                ).onFailure { e ->
                    log.debug(e) { "$instanceName install failed" }
                    kitDir.deleteWithoutFollowingLinks()
                    exitCode = Constants.ExitCodes.ERROR
                }
        }
    }

    /**
     * Fails fast when the cluster has no node in the pool the kit's `type` declares: reports
     * [Event.Kit.RequirementNotMet] and returns true. A kit with no `type` needs no pool.
     */
    private fun requiredNodePoolIsMissing(): Boolean {
        val kitType = config.type ?: return false
        val serverType =
            when (kitType) {
                KitType.DB -> ServerType.Database
                KitType.APP -> ServerType.Stress
            }
        if (clusterState.getHosts(serverType).isNotEmpty()) return false
        eventBus.emit(Event.Kit.RequirementNotMet(kit = config.name, nodeType = kitType.name.lowercase()))
        return true
    }

    /**
     * Refuses an option given to `kit install` itself before the kit name, such as
     * `kit install --kit x clickhouse`. Those options (`--from`, `--kit`, `--size`) belong to the
     * ad-hoc install only, and picocli runs this subcommand without them, so the value would be
     * dropped with no error.
     */
    private fun requireNoParentOptions() {
        val given =
            spec
                ?.parent()
                ?.commandLine()
                ?.parseResult
                ?.matchedOptions()
                .orEmpty()
                .filterNot { it.usageHelp() || it.versionHelp() }
                .map { it.longestName() }
        require(given.isEmpty()) {
            "Options before the kit name (${given.joinToString(", ")}) belong to an ad-hoc install with " +
                "--from <template-dir>; 'kit install ${config.name}' does not use them. To install the " +
                "packaged kit, put its options after the name: easy-db-lab kit install ${config.name} " +
                "[options]. To install an ad-hoc kit, run: easy-db-lab kit install --from <template-dir> " +
                "--kit <name> --size <size>"
        }
    }

    /**
     * Refuses a kit-ref or extension value that is not a kit name, before anything reads the
     * target or writes the instance directory: both become `<kit>-<value>` and the target's own
     * directory name, so `x/../clickhouse` would otherwise land on the installed clickhouse kit.
     */
    private fun requireNamedKitValues() {
        listOfNotNull(config.kitRefArg, config.extensionArg)
            .mapNotNull { argValues[it.variable]?.takeIf { v -> v.isNotBlank() } }
            .forEach { requireKitName(it) }
    }

    /**
     * Validates that the target kit declared by a kit-ref arg exposes the required capability
     * and endpoint types. Fails fast with a clear error rather than letting the bench kit fail
     * at runtime.
     */
    private fun validateKitRefTarget() {
        val kitRefArg = config.kitRefArg ?: return
        val targetName = argValues[kitRefArg.variable]?.takeIf { it.isNotBlank() } ?: return
        KitRefTargetValidator(::lookUpInstalledKit).validate(config.name, kitRefArg, targetName)
    }

    private fun lookUpInstalledKit(targetName: String): KitRefTargetValidator.TargetLookup {
        val configFile = File(context.workspaceFile(targetName), Constants.Kit.CONFIG_FILE)
        return when {
            configFile.isFile ->
                KitRefTargetValidator.TargetLookup.Installed(
                    installConfigYaml.decodeFromString(KitConfig.serializer(), configFile.readText()),
                )
            else -> KitRefTargetValidator.TargetLookup.NotInstalled(configFile.path)
        }
    }

    /**
     * Replaces each `${STORE_*}` in an arg that still holds its kit default (such as
     * `${STORE_PREFIX}data`, which [KitInstallCommandFactory] leaves raw) with the store's value for
     * the instance [instanceName]. A value the user typed is kept as typed.
     */
    private fun resolveStoreDefaults(instanceName: String) {
        val defaulted =
            argValues.filter { (variable, value) ->
                resolvedDefaults[variable] == value && Constants.Kit.STORE_VAR_REFERENCE in value
            }
        if (defaulted.isEmpty()) return
        val store = kitStore.variables(clusterState, instanceName).toMap()
        defaulted.forEach { (variable, value) ->
            argValues[variable] =
                value.replace(Constants.Kit.SHELL_VAR_PATTERN) { match -> store[match.groupValues[1]] ?: match.value }
        }
    }

    /**
     * Computes the directory name for the installed kit.
     *
     * - Kit-ref arg: `<kit>-<target>` (e.g. sysbench-clickhouse) so the same bench kit can
     *   target multiple databases simultaneously.
     * - Extension arg: `<kit>-<extension>` (e.g. postgres-duckdb) so the same kit can be
     *   installed with different extensions simultaneously.
     * - Otherwise: the kit's own name.
     */
    private fun resolveInstanceName(): String {
        config.kitRefArg
            ?.let { argValues[it.variable]?.takeIf { v -> v.isNotBlank() } }
            ?.let { return "${config.name}-$it" }
        config.extensionArg
            ?.let { argValues[it.variable]?.takeIf { v -> v.isNotBlank() } }
            ?.let { return "${config.name}-$it" }
        return config.name
    }

    /**
     * Resolves extension flags into IMAGE, SHARED_PRELOAD_LIBRARIES, and POST_INIT_SQL
     * template variables. Returns an empty map for kits that don't declare an extension arg.
     */
    private fun buildExtensionVars(): Map<String, String> {
        val extArg = config.extensionArg ?: return emptyMap()
        val registry =
            when (source) {
                is InstallTemplateResolver.TemplateSource.Directory ->
                    ExtensionRegistry.fromFile(File(source.dir, "extensions.yaml"))
                is InstallTemplateResolver.TemplateSource.Builtin ->
                    ExtensionRegistry.fromClasspath(source.name)
            }
        val extensionName = argValues[extArg.variable]?.takeIf { it.isNotBlank() }
        val versionVarName = config.args.firstOrNull { it.flag == "--version" }?.variable ?: "POSTGRES_VERSION"
        val postgresVersion = argValues[versionVarName] ?: "17"
        val extConfig =
            ExtensionResolver(registry, postgresVersion).resolve(
                extensions = if (extensionName != null) listOf(extensionName) else emptyList(),
                imageOverride = null,
                additionalPreload = emptyList(),
                additionalCreate = emptyList(),
            )
        val postInitSql =
            if (extConfig.createExtensions.isEmpty()) {
                "[]"
            } else {
                "[${extConfig.createExtensions.joinToString(", ") { "\"CREATE EXTENSION $it\"" }}]"
            }
        return mapOf(
            "IMAGE" to extConfig.image,
            "SHARED_PRELOAD_LIBRARIES" to
                if (extConfig.sharedPreloadLibraries.isEmpty()) {
                    "[]"
                } else {
                    "[${extConfig.sharedPreloadLibraries.joinToString(", ") { "\"$it\"" }}]"
                },
            "POST_INIT_SQL" to postInitSql,
            "PG_MAJOR_VERSION" to postgresVersion.substringBefore("."),
            "POSTGRES_UID" to extConfig.postgresUid.toString(),
            "POSTGRES_GID" to extConfig.postgresGid.toString(),
            "POSTGRES_PORT" to extConfig.postgresPort.toString(),
            "METRICS_PORT" to extConfig.metricsPort.toString(),
        )
    }
}
