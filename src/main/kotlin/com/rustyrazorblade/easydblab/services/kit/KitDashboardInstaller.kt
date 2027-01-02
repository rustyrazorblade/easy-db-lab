package com.rustyrazorblade.easydblab.services.kit

import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.grafana.DashboardDefaults
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.services.DashboardInstallContextFactory
import com.rustyrazorblade.easydblab.services.GrafanaClient
import com.rustyrazorblade.easydblab.services.KitConfig
import com.rustyrazorblade.easydblab.services.KitDashboardInstance
import com.rustyrazorblade.easydblab.services.selectInstanceDashboards
import com.rustyrazorblade.easydblab.services.uidsInstalledElsewhere
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.File

/** Installs a started kit's dashboards into its Grafana folder. */
class KitDashboardInstaller(
    private val grafanaClient: GrafanaClient,
    private val installContextFactory: DashboardInstallContextFactory,
    private val eventBus: EventBus,
) {
    /**
     * Installs the kit's dashboards. Returns false, after reporting each failure, when any
     * dashboard did not reach Grafana: a declared file is missing, the tenant listing or the
     * dashboards cannot be read or rendered, or Grafana rejects one.
     */
    fun install(
        request: KitPhaseRequest,
        config: KitConfig,
        controlHost: ClusterHost,
    ): Boolean {
        val kit = request.kit
        // A telemetry-redirect cluster has no local Grafana — dashboards live on the external stack.
        // Skip cleanly so a successful `start` is not turned into a failure by a missing Grafana.
        if (request.state.initConfig?.telemetryRedirect != null) {
            log.info { "Telemetry redirect is active; skipping kit dashboard installation for ${kit.name}." }
            return true
        }
        val extension = instanceExtension(kit, config)
        val missing = missingDeclaredDashboards(kit, config, extension)
        missing.forEach { path ->
            eventBus.emit(
                Event.Grafana.KitDashboardInstallFailed(kit.name, path, "file not found: ${File(kit.dir, path).absolutePath}"),
            )
        }
        val files = dashboardFiles(kit, config, extension)
        if (files.isEmpty()) return missing.isEmpty()
        val rendered = render(request, config, controlHost, files, extension) ?: return false
        val rejected =
            files.zip(rendered).count { (file, dashboard) ->
                grafanaClient
                    .installDashboard(dashboard = dashboard, controlHost = controlHost, folderName = kit.name)
                    .onFailure { e ->
                        eventBus.emit(
                            Event.Grafana.KitDashboardInstallFailed(kit.name, file.name, e.message ?: e.javaClass.simpleName),
                        )
                    }.isFailure
            }
        return missing.isEmpty() && rejected == 0
    }

    /**
     * The [files] rendered for this instance with the cluster's dashboard defaults, or null, after
     * reporting why, when the tenant listing or the dashboards cannot be read or rendered.
     */
    private fun render(
        request: KitPhaseRequest,
        config: KitConfig,
        controlHost: ClusterHost,
        files: List<File>,
        extension: String,
    ): List<JsonObject>? {
        val kit = request.kit
        val names = files.map { it.name }
        val context =
            runCatching { installContextFactory.forCluster(request.state, controlHost) }.getOrElse { e ->
                eventBus.emit(
                    Event.Grafana.KitDashboardsSkipped(kit.name, names, "listing the tenants in the account bucket failed: ${e.message}"),
                )
                return null
            }
        return runCatching {
            val elsewhere =
                uidsInstalledElsewhere(config.dashboards, extension) { ref ->
                    File(kit.dir, ref.path).takeIf { it.isFile }?.readText()
                }
            KitDashboardInstance(
                kitName = kit.name,
                kitType = config.name,
                dashboards = files.map { it.readText() },
                elsewhere = elsewhere,
            ).rendered()
                .map { DashboardDefaults.apply(Json.parseToJsonElement(it).jsonObject, context) }
        }.getOrElse { e ->
            eventBus.emit(Event.Grafana.KitDashboardsSkipped(kit.name, names, "reading the dashboards failed: ${e.message}"))
            null
        }
    }

    /**
     * The paths of the declared `dashboards` this instance installs (see [selectInstanceDashboards])
     * whose file does not exist in the kit directory. Another extension's dashboard is not this
     * instance's to install, so its file may be absent.
     */
    private fun missingDeclaredDashboards(
        kit: KitDirectory,
        config: KitConfig,
        extension: String,
    ): List<String> =
        selectInstanceDashboards(config.dashboards, extension)
            .map { it.path }
            .filterNot { File(kit.dir, it).isFile }

    /**
     * The dashboard files this instance installs: the kit's declared `dashboards` it selects (see
     * [selectInstanceDashboards]) that exist, or, when it declares none, every JSON file in
     * `dashboards/`.
     */
    private fun dashboardFiles(
        kit: KitDirectory,
        config: KitConfig,
        extension: String,
    ): List<File> {
        if (config.dashboards.isEmpty()) {
            return File(kit.dir, "dashboards")
                .listFiles { _, name -> name.endsWith(".json") }
                .orEmpty()
                .sortedBy { it.name }
        }
        return selectInstanceDashboards(config.dashboards, extension)
            .map { File(kit.dir, it.path) }
            .filter { it.isFile }
    }

    /** The extension this instance was created with, or empty for the plain kit. */
    private fun instanceExtension(
        kit: KitDirectory,
        config: KitConfig,
    ): String = config.extensionArg?.let { kit.resolvedArgs()[it.variable] }.orEmpty()

    private companion object {
        private val log = KotlinLogging.logger {}
    }
}
