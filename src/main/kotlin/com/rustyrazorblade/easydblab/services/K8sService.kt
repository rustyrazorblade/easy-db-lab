package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.Constants
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kubernetes.KubernetesJob
import com.rustyrazorblade.easydblab.kubernetes.KubernetesPod
import io.fabric8.kubernetes.api.model.HasMetadata
import io.fabric8.kubernetes.api.model.batch.v1.Job
import java.nio.file.Path

/**
 * Configuration for creating local persistent volumes.
 *
 * @property dbName Name of the database (used in PV naming)
 * @property localPath Local filesystem path on the node
 * @property ordinals The node ordinals to create a PV for, one PV each: `<template>-<dbName>-<ordinal>`,
 *   pinned to the node with that ordinal
 * @property storageSize Storage capacity (e.g., "100Gi")
 * @property storageClass StorageClass name
 * @property namespace Namespace for PVC binding
 * @property volumeClaimTemplateName Name of the volume claim template
 * @property nodeType The node pool (`db`, `app`) the PVs are on; each PV requires that pool as well
 *   as its ordinal, since db and app nodes both carry ordinals
 */
data class PersistentVolumeConfig(
    val dbName: String,
    val localPath: String,
    val ordinals: List<Int>,
    val storageSize: String,
    val storageClass: String = Constants.K8s.LOCAL_STORAGE_CLASS,
    val namespace: String = "default",
    val volumeClaimTemplateName: String = "data",
    val nodeType: String = ServerType.Cassandra.serverType,
)

/**
 * Operations for applying Kubernetes manifests, YAML, and typed resources.
 */
interface K8sManifestOperations {
    fun applyManifests(
        controlHost: ClusterHost,
        manifestPath: Path,
    ): Result<Unit>

    fun applyManifestFromResources(
        controlHost: ClusterHost,
        resourcePath: String,
    ): Result<Unit>

    fun applyYaml(
        controlHost: ClusterHost,
        yamlContent: String,
    ): Result<Unit>

    fun applyResource(
        controlHost: ClusterHost,
        resource: HasMetadata,
    ): Result<Unit>

    fun labelNode(
        controlHost: ClusterHost,
        nodeName: String,
        labels: Map<String, String>,
    ): Result<Unit>

    /**
     * Deletes node [nodeName] when it belongs to a host that is gone, so a new host can join under the
     * same name. K3s refuses a node whose name is registered with another host's password.
     *
     * The node is stale when its internal IP is not [privateIp]. A node with that IP is the host
     * itself and is kept, as is a name with no node. With the node, its K3s node-password secret is
     * deleted. It returns once the node is gone, since K3s holds a finalizer on each node.
     *
     * @return true when a stale node was deleted
     */
    fun removeStaleNode(
        controlHost: ClusterHost,
        nodeName: String,
        privateIp: String,
    ): Result<Boolean>
}

/**
 * Operations for managing Kubernetes jobs and their pods.
 */
interface K8sJobOperations {
    fun createJob(
        controlHost: ClusterHost,
        namespace: String,
        jobYaml: String,
    ): Result<String>

    fun createJob(
        controlHost: ClusterHost,
        namespace: String,
        job: Job,
    ): Result<String>

    fun deleteJob(
        controlHost: ClusterHost,
        namespace: String,
        jobName: String,
    ): Result<Unit>

    fun getJobsByLabel(
        controlHost: ClusterHost,
        namespace: String,
        labelKey: String,
        labelValue: String,
    ): Result<List<KubernetesJob>>

    fun getPodsForJob(
        controlHost: ClusterHost,
        namespace: String,
        jobName: String,
    ): Result<List<KubernetesPod>>

    fun getPodLogs(
        controlHost: ClusterHost,
        namespace: String,
        podName: String,
        tailLines: Int? = null,
    ): Result<String>
}

/**
 * Operations for managing Kubernetes namespaces, pods, and resource lifecycle.
 */
interface K8sNamespaceOperations {
    fun getObservabilityStatus(controlHost: ClusterHost): Result<String>

    fun deleteObservability(controlHost: ClusterHost): Result<Unit>

    fun waitForPodsReady(
        controlHost: ClusterHost,
        timeoutSeconds: Int,
    ): Result<Unit>

    fun waitForPodsReady(
        controlHost: ClusterHost,
        timeoutSeconds: Int,
        namespace: String,
    ): Result<Unit>

    fun getNamespaceStatus(
        controlHost: ClusterHost,
        namespace: String,
    ): Result<String>

    fun deleteNamespace(
        controlHost: ClusterHost,
        namespace: String,
    ): Result<Unit>

    fun deleteResourcesByLabel(
        controlHost: ClusterHost,
        namespace: String,
        labelKey: String,
        labelValues: List<String>,
    ): Result<Unit>

    fun rolloutRestartDeployment(
        controlHost: ClusterHost,
        name: String,
        namespace: String = Constants.K8s.NAMESPACE,
    ): Result<Unit>

    fun rolloutRestartDaemonSet(
        controlHost: ClusterHost,
        name: String,
        namespace: String = Constants.K8s.NAMESPACE,
    ): Result<Unit>

    /**
     * Waits until every one of [workloads] in [namespace] has finished rolling out, with
     * `kubectl rollout status` semantics (see [RolloutStatus]). Call it after applying a workload:
     * pod readiness alone passes while the old pods are still serving.
     *
     * @return failure naming each unfinished workload and what it is waiting on if they have not
     *   all completed within [timeoutSeconds].
     */
    fun waitForRollouts(
        controlHost: ClusterHost,
        workloads: List<WorkloadRef>,
        namespace: String,
        timeoutSeconds: Int,
    ): Result<Unit>

    /**
     * The [Constants.K8s.CONFIG_HASH_ANNOTATION] on the pod template of each of [workloads] as it runs
     * in [namespace] now; null for a workload that does not exist or carries no hash.
     */
    fun workloadConfigHashes(
        controlHost: ClusterHost,
        workloads: List<WorkloadRef>,
        namespace: String,
    ): Result<Map<WorkloadRef, String?>>
}

/**
 * Operations for managing Kubernetes storage resources.
 */
interface K8sStorageOperations {
    fun scaleStatefulSet(
        controlHost: ClusterHost,
        namespace: String,
        statefulSetName: String,
        replicas: Int,
    ): Result<Unit>

    fun createConfigMap(
        controlHost: ClusterHost,
        namespace: String,
        name: String,
        data: Map<String, String>,
        labels: Map<String, String> = emptyMap(),
    ): Result<Unit>

    fun deleteConfigMap(
        controlHost: ClusterHost,
        namespace: String,
        name: String,
    ): Result<Unit>

    /** Deletes all ConfigMaps in [namespace] whose labels match all entries in [labels]. */
    fun deleteConfigMapsByLabels(
        controlHost: ClusterHost,
        namespace: String,
        labels: Map<String, String>,
    ): Result<Unit>

    fun createLocalPersistentVolumes(
        controlHost: ClusterHost,
        config: PersistentVolumeConfig,
    ): Result<Unit>

    fun deleteLocalPersistentVolumes(
        controlHost: ClusterHost,
        dbName: String,
    ): Result<Unit>

    fun ensureLocalStorageClass(controlHost: ClusterHost): Result<Unit>

    fun ensureLocalStorageWfcClass(controlHost: ClusterHost): Result<Unit>
}

/**
 * Combined K8s service interface, composed from focused operation interfaces.
 */
interface K8sService :
    K8sManifestOperations,
    K8sJobOperations,
    K8sNamespaceOperations,
    K8sStorageOperations,
    K8sPodOperations

/**
 * Default implementation of K8sService that delegates to focused operation classes.
 *
 * Each operation group (manifests, jobs, namespaces, storage, pod exec) is implemented by a
 * dedicated class, following the Single Responsibility Principle. This class composes
 * them via Kotlin's delegation pattern.
 *
 * @property clientProvider Shared provider for creating Kubernetes clients
 * @property eventBus Event bus for emitting domain events
 */
class DefaultK8sService(
    clientProvider: K8sClientProvider,
    eventBus: EventBus,
) : K8sService,
    K8sManifestOperations by DefaultK8sManifestOperations(
        clientProvider,
        eventBus,
    ),
    K8sJobOperations by DefaultK8sJobOperations(
        clientProvider,
        eventBus,
    ),
    K8sNamespaceOperations by DefaultK8sNamespaceOperations(
        clientProvider,
        eventBus,
    ),
    K8sStorageOperations by DefaultK8sStorageOperations(
        clientProvider,
        eventBus,
    ),
    K8sPodOperations by DefaultK8sPodOperations(clientProvider)
