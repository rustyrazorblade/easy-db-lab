package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.common.messageOrString
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.KitStore
import com.rustyrazorblade.easydblab.configuration.TemplateVariables
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.proxy.ToolWrapperInstaller
import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.resilience4j.retry.Retry
import io.github.resilience4j.retry.RetryConfig
import java.io.File

/**
 * Runs the hook scripts that running kits declare for another kit's start or stop, such as Presto
 * refreshing its catalogs when a database kit comes up.
 */
interface KitHookExecutor {
    fun firePostKitStart(triggeringKit: String)

    fun firePostKitStop(triggeringKit: String)
}

/**
 * Runs each matching hook script from the workspace, through [KitProcessEnvironment] so it gets the
 * tool wrappers and the absolute workspace kubeconfig, and retries a failed one with backoff.
 */
class DefaultKitHookExecutor(
    private val context: Context,
    private val clusterStateManager: ClusterStateManager,
    private val eventBus: EventBus,
    private val kitStore: KitStore,
    private val kitProcessEnvironment: KitProcessEnvironment = KitProcessEnvironment(ToolWrapperInstaller(), kitStore),
    private val maxAttempts: Int = MAX_HOOK_ATTEMPTS,
    private val backoffBaseMs: Long = HOOK_BACKOFF_BASE_MS,
    private val startProcess: (ProcessBuilder) -> Process = { it.start() },
) : KitHookExecutor {
    override fun firePostKitStart(triggeringKit: String) {
        val clusterState = clusterStateManager.load()
        fireHooks(triggeringKit, clusterState) { hooks -> hooks.postWorkloadStart }
    }

    override fun firePostKitStop(triggeringKit: String) {
        val clusterState = clusterStateManager.load()
        fireHooks(triggeringKit, clusterState) { hooks -> hooks.postWorkloadStop }
    }

    private fun fireHooks(
        triggeringKit: String,
        clusterState: ClusterState,
        hookSelector: (KitHooks) -> KitHook?,
    ) {
        val runningKits = clusterState.runningKits
        context.workingDirectory
            .listFiles { file -> file.isDirectory }
            .orEmpty()
            .filter { it.name in runningKits }
            .filter { it.name != triggeringKit }
            .sortedBy { it.name }
            .forEach { kitDir ->
                val declaringKit = kitDir.name

                val configYaml = File(kitDir, Constants.Kit.CONFIG_FILE)
                if (!configYaml.isFile) return@forEach

                val config =
                    runCatching {
                        installConfigYaml.decodeFromString(KitConfig.serializer(), configYaml.readText())
                    }.getOrElse { e ->
                        log.warn(e) { "Failed to parse ${Constants.Kit.CONFIG_FILE} for $declaringKit — skipping hooks" }
                        return@forEach
                    }

                val hooks = config.hooks ?: return@forEach
                val hook = hookSelector(hooks) ?: return@forEach

                if (hook.workloads.isNotEmpty() && triggeringKit !in hook.workloads) return@forEach

                val envVars =
                    TemplateVariables
                        .from(
                            state = clusterState,
                            workspace = context.workingDirectory,
                            kitName = declaringKit,
                            storageSize = "",
                            kitStore = kitStore,
                        ).toMap()

                executeHookWithRetry(declaringKit, hook, kitDir, envVars, clusterState)
            }
    }

    private val retryConfig: RetryConfig by lazy {
        RetryConfig
            .custom<Unit>()
            .maxAttempts(maxAttempts)
            .intervalFunction { attempt -> backoffBaseMs * (1L shl (attempt - 1)) }
            .retryOnException { it !is InterruptedException }
            .build()
    }

    private fun executeHookWithRetry(
        declaringKit: String,
        hook: KitHook,
        kitDir: File,
        envVars: Map<String, String>,
        clusterState: ClusterState,
    ) {
        val retry = Retry.of("hook-$declaringKit-${hook.script}", retryConfig)
        val scriptFile = File(kitDir, hook.script).canonicalFile
        require(scriptFile.path.startsWith(kitDir.canonicalPath + File.separator)) {
            "Hook script path '${hook.script}' in kit '$declaringKit' escapes the kit directory"
        }

        // A missing or non-executable script will not fix itself, so it fails at once and no
        // process is started. Only what can be transient reaches the retry below.
        unrunnableReason(scriptFile)?.let { reason ->
            eventBus.emit(Event.Kit.HookFailed(kit = declaringKit, hook = hook.script, reason = reason))
            return
        }

        // A missing workspace kubeconfig will not fix itself either, so it fails before any attempt.
        val builder =
            runCatching {
                kitProcessEnvironment.applyTo(
                    ProcessBuilder(scriptFile.absolutePath).directory(context.workingDirectory).inheritIO(),
                    context.workingDirectory,
                    envVars,
                    clusterState,
                    declaringKit,
                )
            }.getOrElse { e ->
                eventBus.emit(Event.Kit.HookFailed(kit = declaringKit, hook = hook.script, reason = e.messageOrString()))
                return
            }

        // Checked, so a script that exists and is executable but fails to start (a checked
        // IOException such as "Text file busy") is retried like a non-zero exit. The policy
        // retries everything but an interrupt.
        runCatching {
            Retry
                .decorateCheckedSupplier(retry) {
                    val process = startProcess(builder)
                    try {
                        val exitCode = process.waitFor()
                        if (exitCode != 0) throw RuntimeException("hook script exited with code $exitCode")
                    } finally {
                        process.destroyForcibly()
                    }
                }.get()
        }.onFailure { e ->
            if (e is InterruptedException) Thread.currentThread().interrupt()
            val cause = e.cause ?: e
            eventBus.emit(
                Event.Kit.HookFailed(
                    kit = declaringKit,
                    hook = hook.script,
                    reason = cause.message ?: "unknown error",
                ),
            )
        }
    }

    /** Why [scriptFile] cannot be run at all, or null when it is a regular, executable file. */
    private fun unrunnableReason(scriptFile: File): String? =
        when {
            !scriptFile.isFile -> "hook script not found: ${scriptFile.path}"
            !scriptFile.canExecute() -> "hook script is not executable: ${scriptFile.path}"
            else -> null
        }

    companion object {
        private val log = KotlinLogging.logger {}
        private const val MAX_HOOK_ATTEMPTS = 3
        private const val HOOK_BACKOFF_BASE_MS = 1000L
    }
}
