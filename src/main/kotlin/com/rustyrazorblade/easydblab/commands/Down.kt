package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.commands.managed.ManagedClusterCommands
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.messageOrString
import com.rustyrazorblade.easydblab.common.reason
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.TailFlushRecord
import com.rustyrazorblade.easydblab.configuration.TailSignal
import com.rustyrazorblade.easydblab.configuration.aws.vpcId
import com.rustyrazorblade.easydblab.configuration.aws.vpcSupplied
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.providers.aws.DiscoveredResources
import com.rustyrazorblade.easydblab.providers.aws.TeardownMode
import com.rustyrazorblade.easydblab.providers.aws.TeardownResult
import com.rustyrazorblade.easydblab.proxy.SocksProxyService
import com.rustyrazorblade.easydblab.proxy.TunnelStopResult
import com.rustyrazorblade.easydblab.services.BackendState
import com.rustyrazorblade.easydblab.services.DeviceRemoval
import com.rustyrazorblade.easydblab.services.PlanReview
import com.rustyrazorblade.easydblab.services.TailFlushFailed
import com.rustyrazorblade.easydblab.services.TailnetCleanup
import com.rustyrazorblade.easydblab.services.TeardownBackupService
import com.rustyrazorblade.easydblab.services.TeardownOptions
import com.rustyrazorblade.easydblab.services.TeardownPlanner
import com.rustyrazorblade.easydblab.services.aws.AwsInfrastructureService
import com.rustyrazorblade.easydblab.services.aws.DataBucketTeardown
import io.github.oshai.kotlinlogging.KotlinLogging
import org.koin.core.component.inject
import picocli.CommandLine
import java.io.IOException

/**
 * Shut down AWS infrastructure using direct AWS API calls.
 *
 * This command provides multiple modes of operation:
 * - Default: Tear down the current cluster's VPC (from cluster state)
 * - VPC ID: Tear down a specific VPC by ID
 * - --all: Tear down all VPCs that carry the legacy marker tag ([Constants.Vpc.LEGACY_TAG_KEY])
 * - --packer: Tear down the packer infrastructure VPC
 *
 * Resources are deleted in the correct dependency order:
 * EMR Clusters -> EC2 Instances -> NAT Gateways -> Security Groups ->
 * Route Tables -> Subnets -> Internet Gateway -> VPC
 */
@RequireProfileSetup
@CommandLine.Command(
    name = "down",
    description = ["Shut down AWS infrastructure"],
)
@Suppress("TooManyFunctions")
class Down : PicoBaseCommand() {
    @CommandLine.Parameters(
        index = "0",
        arity = "0..1",
        description = ["Optional VPC ID to tear down a specific VPC"],
    )
    var vpcId: String? = null

    @CommandLine.Option(
        names = ["--all"],
        description = ["Tear down all VPCs tagged with ${Constants.Vpc.LEGACY_TAG_KEY}=${Constants.Vpc.TAG_VALUE}"],
    )
    var teardownAll = false

    @CommandLine.Option(
        names = ["--packer"],
        description = ["Tear down the packer infrastructure VPC"],
    )
    var teardownPacker = false

    @CommandLine.Option(
        names = ["--dry-run"],
        description = ["Preview what would be deleted without actually deleting"],
    )
    var dryRun = false

    @CommandLine.Option(
        names = ["--auto-approve", "-a", "--yes"],
        description = ["Auto approve changes without confirmation prompt"],
    )
    var autoApprove = false

    @CommandLine.Option(
        names = ["--force"],
        description = [
            "Skip the pre-teardown save of logs, metrics, traces and annotations, and tear down anyway. " +
                "The signals not yet in S3 are listed before the confirmation prompt.",
        ],
    )
    var force = false

    private val teardownService: AwsInfrastructureService by inject()
    private val dataBucketTeardown: DataBucketTeardown by inject()
    private val tailnetCleanup: TailnetCleanup by inject()
    private val planner: TeardownPlanner by inject()
    private val teardownBackupService: TeardownBackupService by inject()
    private val socksProxyService: SocksProxyService by inject()
    private val log = KotlinLogging.logger {}

    private companion object {
        /** The step a tunnel failure names: it fails every signal before the save starts. */
        const val TUNNEL_STEP = "SOCKS tunnel to the control node"

        /** The step a failure of the save itself names, as opposed to one of its signals. */
        const val SAVE_STEP = "pre-teardown save"
    }

    /**
     * How much of a VPC a teardown may remove: all of it ([Whole], the cluster state says easy-db-lab
     * created it), only what its tags mark as easy-db-lab's ([ByTags], no state to ask), or one
     * cluster's own resources in a VPC the user supplied ([SuppliedCluster]).
     */
    private sealed interface VpcScope {
        data object Whole : VpcScope

        data object ByTags : VpcScope

        data class SuppliedCluster(
            val clusterId: String,
        ) : VpcScope
    }

    /**
     * The process exit code. Set to [Constants.ExitCodes.ERROR] when the pre-teardown backup aborts
     * the teardown, when the teardown completes with errors, or when the user declines the
     * confirmation prompt, so a caller scripting `down` never mistakes those for success.
     */
    private var exitCode = 0

    override fun call(): Int {
        super.call()
        return exitCode
    }

    /**
     * How a teardown ended: it ran (successfully or not, or it had nothing to do), the
     * pre-teardown flush failed and aborted it with no infrastructure removed, or it was a dry run
     * that only previewed what would be removed.
     */
    private sealed interface TeardownOutcome {
        data class Finished(
            val result: TeardownResult,
        ) : TeardownOutcome

        data object FlushAborted : TeardownOutcome

        /**
         * `--dry-run`: the preview was reported and nothing changed, locally or remotely. The
         * tunnel, the tailnet device and the cluster state are left exactly as they were.
         *
         * [failure] is set when there was nothing to preview (no cluster state, or no VPC and no
         * tailnet device recorded): the dry run fails as the teardown would, and still changes
         * nothing.
         */
        data class DryRun(
            val failure: TeardownResult? = null,
        ) : TeardownOutcome
    }

    private val options: TeardownOptions
        get() =
            TeardownOptions(
                vpcId = vpcId,
                all = teardownAll,
                packer = teardownPacker,
                dryRun = dryRun,
                autoApprove = autoApprove,
            )

    override fun execute() {
        ManagedClusterCommands.bound(getKoin())?.let { return it.down(this) }
        val mode = planner.modeFor(options)

        eventBus.emit(Event.Teardown.Starting)

        var result =
            when (val outcome = executeTeardown(mode)) {
                TeardownOutcome.FlushAborted -> {
                    exitCode = Constants.ExitCodes.ERROR
                    return
                }
                is TeardownOutcome.DryRun -> {
                    outcome.failure?.let(::reportResult)
                    return
                }
                is TeardownOutcome.Finished -> outcome.result
            }

        // Kill the proxy process and remove its state file after AWS operations complete.
        cleanupSocks5Proxy()

        // Only clear cluster state on successful teardown to preserve VPC ID for retries
        if (result.success && (mode == TeardownMode.CurrentCluster || mode is TeardownMode.SpecificVpc)) {
            result = removeTailscaleDevice(result)
            updateClusterState()
        }

        // Report results
        reportResult(result)
    }

    /**
     * Saves the cluster's tail once the current-cluster teardown is certain to go ahead: its preview
     * found resources and the operator confirmed. The save leaves Loki and Mimir stopped and the OTel
     * collector deleted, so it must not run for a teardown that is then declined.
     *
     * Only the current-cluster teardown of a running cluster saves its tail: the other modes
     * (`--all`, `--packer`, a specific VPC id) do not map to a single reachable control node, and
     * `--force` skips it outright. A save an earlier `down` completed is skipped whole, before any
     * tunnel is opened: that `down`'s teardown then failed part-way, and the control node may be
     * gone. Otherwise logs and metrics an earlier `down` saved are skipped: Loki and Mimir are
     * already at 0 and hold nothing new, and the collector stop, the Tempo drain, the profiles report
     * and the annotations backup run again. When any signal fails, every other step still finishes,
     * nothing is undone and nothing is started again (owner decision, 2026-09-26), and the teardown
     * does not run.
     *
     * @return whether the teardown may go ahead.
     */
    private fun saveTailBeforeTeardown(): Boolean {
        val state = stateToSave() ?: return true

        val record = state.tailFlush ?: TailFlushRecord()
        val completedAt = record.saveCompletedAt
        // A complete save put every signal in S3; the ones it did not record were saved when it completed.
        val completeSave = completedAt?.let { at -> (TailSignal.entries - TailSignal.PROFILES).associateWith { at } }.orEmpty()
        val saved = completeSave + record.signals.mapValues { it.value.completedAt }
        if (saved.isNotEmpty()) {
            eventBus.emit(Event.Teardown.TailAlreadySaved(saved.entries.associate { (signal, at) -> signal.description to at.toString() }))
        }
        if (completedAt != null) return true

        val controlHost = state.getControlHost()
        if (controlHost == null) {
            eventBus.emit(Event.Teardown.BackupSkipped("no control node found in cluster state"))
            return true
        }

        eventBus.emit(Event.Teardown.BackupStarting)
        // The tunnel is established here, before clearProxySystemProperties()/cleanupSocks5Proxy() tear
        // it down. A tunnel failure touched nothing and fails every signal the save would have saved.
        // Either failure stops `down` with the standard "no infrastructure removed / --force"
        // guidance rather than a raw stack trace. A network mode that needs no tunnel reaches the
        // control node directly, so no tunnel is started.
        runCatching {
            if (state.networkMode.needsTunnel) socksProxyService.ensureRunning(controlHost)
        }.onFailure { failure ->
            // `up` records observabilityDeployStarted in state.json just before it starts the
            // observability deploy. Unset means no Loki, Mimir or Tempo ever ran, so no tail exists
            // and the tunnel failure (an `up` that stopped before the control node was usable) must
            // not block the teardown for good. Set means a backend may hold data: abort below.
            if (!state.observabilityDeployStarted) {
                log.warn(failure) { "The SOCKS tunnel to the control node failed and no observability stack was ever deployed" }
                eventBus.emit(
                    Event.Teardown.BackupSkipped(
                        "the tunnel to the control node failed and `up` never started the observability stack, so no tail was collected",
                    ),
                )
                return true
            }
            log.error(failure) { "The SOCKS tunnel to the control node failed before the pre-teardown save" }
            eventBus.emit(unsavedAbort(state, TUNNEL_STEP, failure))
            return false
        }
        return runCatching { teardownBackupService.backupBeforeTeardown(controlHost, state).getOrThrow() }.fold(
            onSuccess = { true },
            onFailure = { failure ->
                eventBus.emit(abortEvent(failure, state))
                false
            },
        )
    }

    /**
     * The cluster state whose tail the current-cluster teardown saves, or null when there is nothing
     * to save: no state, infrastructure not up, or telemetry redirected to an external stack. Each
     * skip says why.
     */
    private fun stateToSave(): ClusterState? {
        if (!clusterStateManager.exists()) return null
        val state = clusterStateManager.load()
        if (!state.isInfrastructureUp()) {
            eventBus.emit(Event.Teardown.BackupSkipped("cluster infrastructure is not up"))
            return null
        }
        // A redirect cluster runs no local Mimir, Loki or Grafana, so there is nothing to flush or
        // back up here; the data already lives on the external stack.
        val redirect = state.initConfig?.telemetryRedirect
        if (redirect != null) {
            eventBus.emit(
                Event.Teardown.BackupSkipped(
                    "telemetry is redirected to ${redirect.metrics}; there is no local stack to flush",
                ),
            )
            return null
        }
        return state
    }

    /**
     * Lists what `--force` will not save, with the teardown preview and before the confirmation
     * prompt, so the operator decides with it in view.
     */
    private fun reportForceSkipsTail() {
        val state = stateToSave() ?: return
        eventBus.emit(Event.Teardown.ForceSkipsTail(teardownBackupService.unsavedSignals(state).map { it.description }))
    }

    /**
     * The report of a save that failed. A [TailFlushFailed] names each failed signal, its step, and
     * the workloads as the save left them; any other failure is the save's own (writing the record,
     * for one), which fails every signal still unsaved.
     */
    private fun abortEvent(
        failure: Throwable,
        state: ClusterState,
    ): Event.Teardown.BackupFailedAbort =
        when (failure) {
            is TailFlushFailed ->
                Event.Teardown.BackupFailedAbort(
                    failures =
                        failure.failures.values.map {
                            Event.Teardown.BackupFailedAbort.SignalFailure(
                                signal = it.signal.description,
                                step = it.step.description,
                                reason = it.cause?.reason() ?: it.message.orEmpty(),
                                unreached = it.unreached,
                            )
                        },
                    backends = failure.backends.mapValues { it.value.description },
                    stoppedWorkloads =
                        failure.backends
                            .filterValues { it != BackendState.RUNNING && it != BackendState.UNREACHED }
                            .keys
                            .toList(),
                )
            else -> {
                log.error(failure) { "The pre-teardown save failed" }
                unsavedAbort(state, SAVE_STEP, failure)
            }
        }

    /** A failure at [step] that fails every signal not yet saved. */
    private fun unsavedAbort(
        state: ClusterState,
        step: String,
        failure: Throwable,
    ) = Event.Teardown.BackupFailedAbort(
        failures =
            teardownBackupService.unsavedSignals(state).map {
                Event.Teardown.BackupFailedAbort.SignalFailure(
                    signal = it.description,
                    step = step,
                    reason = failure.reason(),
                )
            },
    )

    /**
     * Executes the teardown based on the specified mode.
     */
    private fun executeTeardown(mode: TeardownMode): TeardownOutcome =
        when (mode) {
            is TeardownMode.CurrentCluster -> teardownCurrentCluster()
            is TeardownMode.SpecificVpc ->
                teardownSpecificVpc(mode.vpcId, saveTail = false, scope = scopeForNamedVpc(mode.vpcId))
            is TeardownMode.AllTagged -> teardownAllTagged()
            is TeardownMode.PackerInfrastructure -> teardownPackerInfrastructure()
        }

    /**
     * The scope of `down <vpc-id>`: the supplied-VPC cluster when the workspace state says so,
     * otherwise the VPC's own tags decide, because no state can say who created it.
     */
    private fun scopeForNamedVpc(vpcId: String): VpcScope = suppliedVpcClusterFor(vpcId)?.let(VpcScope::SuppliedCluster) ?: VpcScope.ByTags

    /**
     * The workspace cluster's ID when [vpcId] is the VPC that cluster was given with `init --vpc`,
     * otherwise null. `down <vpc-id>` for that VPC removes only that cluster's resources: the VPC
     * is the user's, whichever way it is named.
     */
    private fun suppliedVpcClusterFor(vpcId: String): String? =
        clusterStateManager
            .takeIf { it.exists() }
            ?.load()
            ?.takeIf { it.vpcSupplied && it.vpcId == vpcId }
            ?.clusterId

    /**
     * Unpublishes the SOCKS proxy port just before infrastructure is removed. The control node (and
     * its SSH tunnel) is terminated during teardown, which would break mid-flight proxy connections;
     * AWS API calls never need the proxy, only private cluster network access does.
     */
    private fun beforeRemovingInfrastructure() = clearProxySystemProperties()

    /**
     * Tears down the current cluster using VPC ID from cluster state.
     *
     * A cluster whose VPC is already gone but whose tailnet device is still recorded is a previous
     * `down` that removed the infrastructure and failed only the device removal. There is no VPC
     * left to tear down, so this succeeds with nothing deleted and lets the device removal retry;
     * under `--dry-run` it only reports that the device would be removed.
     */
    private fun teardownCurrentCluster(): TeardownOutcome {
        // Get the VPC ID from cluster state
        if (!clusterStateManager.exists()) {
            eventBus.emit(Event.Teardown.NoClusterState)
            return nothingToTearDown(TeardownResult.Companion.failure("No cluster state found"))
        }

        val clusterState = clusterStateManager.load()
        val currentVpcId = clusterState.vpcId

        val deviceId = clusterState.tailscaleDeviceId
        if (currentVpcId == null && !deviceId.isNullOrBlank()) {
            if (dryRun) {
                eventBus.emit(Event.Teardown.DryRunDeviceRemovalPreview(deviceId))
                return TeardownOutcome.DryRun()
            }
            return TeardownOutcome.Finished(TeardownResult.success(emptyList()))
        }

        if (currentVpcId == null) {
            eventBus.emit(Event.Teardown.NoVpcId(clusterState.name))
            return nothingToTearDown(TeardownResult.Companion.failure("No VPC ID in cluster state"))
        }

        // A VPC from `init --vpc` is the user's: remove only this cluster's own tagged resources, never the VPC.
        val scope = if (clusterState.vpcSupplied) VpcScope.SuppliedCluster(clusterState.clusterId) else VpcScope.Whole
        return teardownSpecificVpc(currentVpcId, saveTail = true, scope = scope)
    }

    /**
     * The outcome when the cluster state names nothing to tear down: [failure] either way, but a
     * dry run reports it as a [TeardownOutcome.DryRun], so nothing, the tunnel included, is touched.
     */
    private fun nothingToTearDown(failure: TeardownResult): TeardownOutcome =
        if (dryRun) TeardownOutcome.DryRun(failure) else TeardownOutcome.Finished(failure)

    /**
     * Tears down a specific VPC by ID.
     *
     * The preview, the dry run and the confirmation all come first. Only once the teardown is
     * certain to go ahead does [saveTail] run the pre-teardown flush, and only once that succeeded
     * is any infrastructure removed. A removal that fails after the flush restores nothing: the
     * owner wants the cluster down, so Loki and Mimir stay at 0 and the failure is reported.
     */
    private fun teardownSpecificVpc(
        targetVpcId: String,
        saveTail: Boolean,
        scope: VpcScope,
    ): TeardownOutcome {
        eventBus.emit(Event.Teardown.PreparingVpc(targetVpcId))

        val stop =
            previewAndConfirm(
                preview = teardown(targetVpcId, scope, dryRun = true),
                noneFound = Event.Teardown.NoResourcesFound,
                summarize = { it.first().summary() },
                beforeDryRunCheck = { if (saveTail && force) reportForceSkipsTail() },
            )
        if (stop != null) return stop

        if (saveTail && !force && !saveTailBeforeTeardown()) return TeardownOutcome.FlushAborted

        beforeRemovingInfrastructure()
        return TeardownOutcome.Finished(teardown(targetVpcId, scope, dryRun = false))
    }

    /**
     * Tears down [vpcId] as [scope] says: the whole VPC, only what its tags mark as easy-db-lab's,
     * or only one cluster's own resources inside a user-supplied VPC.
     */
    private fun teardown(
        vpcId: String,
        scope: VpcScope,
        dryRun: Boolean,
    ): TeardownResult =
        when (scope) {
            VpcScope.Whole -> teardownService.teardownVpc(vpcId, dryRun)
            VpcScope.ByTags -> teardownService.teardownVpcByTags(vpcId, dryRun)
            is VpcScope.SuppliedCluster -> teardownService.teardownClusterInSuppliedVpc(vpcId, scope.clusterId, dryRun)
        }

    /**
     * Tears down all VPCs that carry the legacy marker tag.
     */
    private fun teardownAllTagged(): TeardownOutcome {
        // The search itself reports what it looks for (Infra.VpcTeardownSearching).
        val stop =
            previewAndConfirm(
                preview = teardownService.teardownAllTagged(dryRun = true, includePackerVpc = teardownPacker),
                noneFound = Event.Teardown.NoTaggedVpcsFound,
                summarize = planner::summarizeAll,
            )
        if (stop != null) return stop

        beforeRemovingInfrastructure()
        val result = teardownService.teardownAllTagged(dryRun = false, includePackerVpc = teardownPacker)

        // Also handle all data buckets when tearing down all resources
        if (result.success) {
            dataBucketTeardown.deleteEmptyBuckets()
        }

        return TeardownOutcome.Finished(result)
    }

    /**
     * Tears down the packer infrastructure VPC.
     */
    private fun teardownPackerInfrastructure(): TeardownOutcome {
        eventBus.emit(Event.Teardown.FindingPackerVpc)

        val stop =
            previewAndConfirm(
                preview = teardownService.teardownPackerInfrastructure(dryRun = true),
                noneFound = Event.Teardown.NoPackerVpcFound,
                summarize = { it.first().summary() },
            )
        if (stop != null) return stop

        beforeRemovingInfrastructure()
        return TeardownOutcome.Finished(teardownService.teardownPackerInfrastructure(dryRun = false))
    }

    /**
     * Takes [preview] through the planner's preview, dry-run and confirmation steps.
     *
     * @return the outcome to stop with, or null when the teardown goes ahead
     */
    private fun previewAndConfirm(
        preview: TeardownResult,
        noneFound: Event.Teardown,
        summarize: (List<DiscoveredResources>) -> String,
        beforeDryRunCheck: () -> Unit = {},
    ): TeardownOutcome? =
        when (val review = planner.review(options, preview, noneFound, summarize, beforeDryRunCheck)) {
            PlanReview.Proceed -> null
            is PlanReview.NothingFound -> TeardownOutcome.Finished(review.preview)
            PlanReview.DryRunReported -> TeardownOutcome.DryRun()
            PlanReview.Declined -> TeardownOutcome.Finished(TeardownResult.Companion.failure("Teardown cancelled by user"))
        }

    /**
     * Reports the result of the teardown operation and sets the exit code from it, so a teardown
     * that failed or that the user declined at the prompt exits non-zero.
     */
    private fun reportResult(result: TeardownResult) {
        if (result.success) {
            eventBus.emit(Event.Teardown.CompletedSuccessfully)
        } else {
            eventBus.emit(Event.Teardown.CompletedWithErrors(result.errors))
            exitCode = Constants.ExitCodes.ERROR
        }
    }

    /**
     * Unpublishes the SOCKS proxy port so the cluster clients stop routing through the tunnel before
     * it is torn down. AWS SDK calls already go direct (the proxy is never applied to them), so this
     * only affects cluster-internal clients, which teardown no longer needs.
     */
    internal fun clearProxySystemProperties() {
        System.clearProperty(Constants.Proxy.PORT_PROPERTY)
        log.debug { "Cleared published SOCKS proxy port property for teardown" }
    }

    /**
     * Stops the SOCKS5 tunnel through [SocksProxyService.stop], the same path `socks stop` takes:
     * it ends the `ssh -N -D` process, deletes `.socks5-proxy-state` and removes the port from the
     * proxy env file, all in [Context.workingDirectory]. Resolving them against the process cwd
     * instead would miss them whenever `workingDirectory` is set explicitly (long-running
     * `Server`/`Repl`, tests), orphaning the tunnel process at teardown.
     */
    internal fun cleanupSocks5Proxy() {
        when (val result = socksProxyService.stop()) {
            is TunnelStopResult.Stopped -> eventBus.emit(Event.Teardown.Socks5ProxyStopped(result.pid))
            TunnelStopResult.NotRunning -> Unit
            // The teardown goes on; the tunnel's PID stays recorded so it can still be found and stopped.
            is TunnelStopResult.StopFailed -> eventBus.emit(Event.Teardown.Socks5ProxyStopFailed(result.pid))
        }
    }

    /**
     * Mark infrastructure as DOWN and clear resource data in cluster state.
     */
    private fun updateClusterState() {
        try {
            if (clusterStateManager.exists()) {
                val clusterState = clusterStateManager.load()

                // Delete Tailscale auth key if it exists
                tailnetCleanup.deleteAuthKey(clusterState.tailscaleAuthKeyId)

                // Stop the data bucket's request metrics. The bucket and its objects are the
                // owner's data and are never expired or deleted here.
                dataBucketTeardown.stopMetrics(clusterState)

                clusterStateManager.update {
                    it.markInfrastructureDown()
                    it.updateHosts(emptyMap())
                    it.updateInfrastructure { null }
                    it.updateTailscaleAuthKeyId(null)
                }
                eventBus.emit(Event.Teardown.ClusterStateMarkedDown)
            }
        } catch (e: IOException) {
            // The state loaded successfully earlier in this run, so only reading it again, waiting
            // for another command's state lock, or saving it can fail here: all are IOExceptions.
            reportClusterStateFailure(e)
        }
    }

    private fun reportClusterStateFailure(e: Exception) {
        log.warn(e) { "Failed to update cluster state, continuing anyway" }
        eventBus.emit(Event.Teardown.ClusterStateUpdateFailed(e.messageOrString()))
    }

    /**
     * Removes this cluster's control node from the tailnet, by the device ID `tailscale start`
     * recorded.
     *
     * Unlike the auth key, a device left behind is visible clutter that keeps advertising this
     * cluster's subnet route, so a failure here fails `down` (non-zero exit, the reason listed
     * with the teardown errors) and the ID stays in state for the next `down` to retry. The rest
     * of the cluster state is still cleared; [teardownCurrentCluster] retries on the recorded ID
     * alone, without a VPC ID.
     *
     * @return [result] unchanged when there was nothing to remove or it was removed; otherwise a
     *   failed result carrying the reason.
     */
    private fun removeTailscaleDevice(result: TeardownResult): TeardownResult {
        if (!clusterStateManager.exists()) return result
        val clusterState = clusterStateManager.load()
        return when (val removal = tailnetCleanup.removeDevice(clusterState.tailscaleDeviceId)) {
            DeviceRemoval.NoneRecorded -> result
            is DeviceRemoval.Failed -> result.copy(success = false, errors = result.errors + removal.reason)
            is DeviceRemoval.Removed -> {
                clusterStateManager.update { it.tailscaleDeviceId = null }
                result
            }
        }
    }
}
