package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.configuration.eks.EksConstants
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.eks.Eks
import com.rustyrazorblade.easydblab.providers.aws.AwsTimeoutException
import com.rustyrazorblade.easydblab.providers.aws.eks.EksApi
import com.rustyrazorblade.easydblab.providers.aws.eks.EksClusterView
import com.rustyrazorblade.easydblab.providers.aws.eks.EksNodegroupView
import com.rustyrazorblade.easydblab.providers.aws.eks.EksStatus
import com.rustyrazorblade.easydblab.providers.aws.eks.EksUpdateView
import com.rustyrazorblade.easydblab.providers.aws.isTransientAwsFailure
import software.amazon.awssdk.core.exception.SdkException
import java.time.Duration
import java.time.Instant

/**
 * The time a wait reads and the pause between its looks. A port, so the wait tests run on a fake
 * clock that moves when the wait sleeps, and no test sleeps.
 */
interface EksPollClock {
    /** The current instant. */
    fun now(): Instant

    /** Pauses for [duration]. */
    fun sleep(duration: Duration)
}

/** [EksPollClock] on the system clock and `Thread.sleep`. */
object SystemEksPollClock : EksPollClock {
    override fun now(): Instant = Instant.now()

    override fun sleep(duration: Duration) = Thread.sleep(duration.toMillis())
}

/**
 * The waits of an EKS `up` and `down`: each asks EKS every [interval] until the resource reaches
 * the state the step needs, a state it cannot leave, or the timeout.
 *
 * A failed state (`FAILED`, `CREATE_FAILED`, `DELETE_FAILED`, `DEGRADED`) ends the wait at once
 * with the resource's health issues, since waiting out the timeout would only hide them. A look
 * that fails transiently (a throttle, a 5xx, a network failure) is looked at again; any other
 * failure ends the wait with its own exception. Each look emits [Eks.WaitProgress].
 */
class EksWaits(
    private val api: EksApi,
    private val eventBus: EventBus,
    private val clock: EksPollClock = SystemEksPollClock,
    private val interval: Duration = EksConstants.POLL_INTERVAL,
) {
    private companion object {
        val CLUSTER_FAILED = setOf(EksStatus.FAILED)
        val NODEGROUP_FAILED = setOf(EksStatus.CREATE_FAILED, EksStatus.DELETE_FAILED, EksStatus.DEGRADED)
        val CHANGING = setOf(EksStatus.CREATING, EksStatus.UPDATING)
    }

    /** What one look decided. */
    private sealed interface Verdict<out T> {
        data class Done<T>(
            val value: T,
        ) : Verdict<T>

        data class Failed(
            val message: String,
        ) : Verdict<Nothing>

        data object Again : Verdict<Nothing>
    }

    /** Waits until the cluster [name] is `ACTIVE`; fails on `FAILED` or when it is gone. */
    fun clusterActive(name: String): EksClusterView =
        poll("EKS cluster $name", EksConstants.CLUSTER_TIMEOUT, { api.describeCluster(name) }, { it?.status }) { view ->
            when {
                view == null -> Verdict.Failed("EKS cluster $name is gone")
                view.status == EksStatus.ACTIVE -> Verdict.Done(view)
                view.status in CLUSTER_FAILED -> Verdict.Failed(failed("EKS cluster $name", view.status, view.issues))
                else -> Verdict.Again
            }
        }

    /** Waits until the cluster [name] is neither creating nor updating; returns it, or null when it is gone. */
    fun clusterSettled(name: String): EksClusterView? =
        poll("EKS cluster $name", EksConstants.CLUSTER_TIMEOUT, { api.describeCluster(name) }, { it?.status }) { view ->
            if (view != null && view.status in CHANGING) Verdict.Again else Verdict.Done(view)
        }

    /** Waits until the cluster [name] is gone; a cluster has no failed-delete state, so only the timeout ends it early. */
    fun clusterGone(name: String) {
        poll("EKS cluster $name", EksConstants.CLUSTER_TIMEOUT, { api.describeCluster(name) }, { it?.status }) { view ->
            if (view == null) Verdict.Done(Unit) else Verdict.Again
        }
    }

    /** Waits until the node group [name] of [clusterName] is `ACTIVE`; fails on a failed state or when it is gone. */
    fun nodegroupActive(
        clusterName: String,
        name: String,
    ): EksNodegroupView =
        pollNodegroup(clusterName, name) { view ->
            when {
                view == null -> Verdict.Failed("EKS node group $name is gone")
                view.status == EksStatus.ACTIVE -> Verdict.Done(view)
                view.status in NODEGROUP_FAILED -> Verdict.Failed(failed("EKS node group $name", view.status, view.issues))
                else -> Verdict.Again
            }
        }

    /** Waits until the node group [name] is neither creating nor updating; returns it, or null when it is gone. */
    fun nodegroupSettled(
        clusterName: String,
        name: String,
    ): EksNodegroupView? =
        pollNodegroup(clusterName, name) { view ->
            if (view != null && view.status in CHANGING) Verdict.Again else Verdict.Done(view)
        }

    /** Waits until the node group [name] is gone; fails when its delete fails. */
    fun nodegroupGone(
        clusterName: String,
        name: String,
    ) {
        pollNodegroup(clusterName, name) { view ->
            when {
                view == null -> Verdict.Done(null)
                view.status == EksStatus.DELETE_FAILED ->
                    Verdict.Failed(failed("EKS node group $name", view.status, view.issues))
                else -> Verdict.Again
            }
        }
    }

    /** Waits until the update [updateId] of [clusterName] is `Successful`; fails when it fails or is cancelled. */
    fun updateSuccessful(
        clusterName: String,
        updateId: String,
    ): EksUpdateView =
        poll(
            "EKS cluster $clusterName update $updateId",
            EksConstants.ENDPOINT_UPDATE_TIMEOUT,
            { api.describeUpdate(clusterName, updateId) },
            { it.status },
        ) { update ->
            when (update.status) {
                EksStatus.UPDATE_SUCCESSFUL -> Verdict.Done(update)
                EksStatus.UPDATE_FAILED, EksStatus.UPDATE_CANCELLED ->
                    Verdict.Failed(failed("EKS cluster $clusterName update $updateId", update.status, update.errors))
                else -> Verdict.Again
            }
        }

    private fun <T> pollNodegroup(
        clusterName: String,
        name: String,
        decide: (EksNodegroupView?) -> Verdict<T>,
    ): T =
        poll(
            "EKS node group $name",
            EksConstants.NODE_GROUP_TIMEOUT,
            { api.describeNodegroup(clusterName, name) },
            { it?.status },
            decide,
        )

    private fun failed(
        resource: String,
        status: String,
        issues: List<String>,
    ): String {
        val detail = if (issues.isEmpty()) "EKS reports no health issues" else issues.joinToString("; ")
        return "$resource is $status: $detail"
    }

    private fun <V, T> poll(
        resource: String,
        timeout: Duration,
        look: () -> V,
        stateOf: (V) -> String?,
        decide: (V) -> Verdict<T>,
    ): T {
        val start = clock.now()
        while (true) {
            val verdict =
                try {
                    val view = look()
                    progress(resource, stateOf(view) ?: "gone", start)
                    decide(view)
                } catch (e: SdkException) {
                    if (!isTransientAwsFailure(e)) throw e
                    progress(resource, "unreachable (${e.message})", start)
                    Verdict.Again
                }
            when (verdict) {
                is Verdict.Done -> return verdict.value
                is Verdict.Failed -> error(verdict.message)
                Verdict.Again -> Unit
            }
            if (Duration.between(start, clock.now()) >= timeout) {
                throw AwsTimeoutException("Timeout waiting for $resource after ${timeout.toMinutes()} minutes")
            }
            clock.sleep(interval)
        }
    }

    private fun progress(
        resource: String,
        state: String,
        start: Instant,
    ) {
        eventBus.emit(Eks.WaitProgress(resource, state, Duration.between(start, clock.now()).seconds))
    }
}
