package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.K3sDiagnostics.clusterDiagnostics
import com.rustyrazorblade.easydblab.K3sPreloadedImages.PAUSE_IMAGE
import com.rustyrazorblade.easydblab.common.Constants
import io.fabric8.kubernetes.api.model.HasMetadata
import io.fabric8.kubernetes.api.model.PersistentVolumeClaim
import io.fabric8.kubernetes.api.model.PersistentVolumeClaimBuilder
import io.fabric8.kubernetes.api.model.PodBuilder
import io.fabric8.kubernetes.api.model.Quantity
import io.fabric8.kubernetes.client.KubernetesClient
import io.fabric8.kubernetes.client.KubernetesClientException
import io.fabric8.kubernetes.client.dsl.base.PatchContext
import io.fabric8.kubernetes.client.dsl.base.PatchType
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.assertj.core.api.Assertions.assertThat

/**
 * The cluster helpers of [K8sServiceIntegrationTest]: apply a manifest and assert each kind of
 * object exists, wait on PV and PVC phases, label nodes, and make a claim with a consuming pod.
 *
 * They live in a base class so the test class holds only its tests, its one K3s container and its
 * setup. Every helper works on [client] in the `default` namespace, the namespace the test applies
 * everything to.
 */
open class K8sClusterTestBase {
    protected companion object {
        const val DEFAULT_NAMESPACE = "default"
    }

    protected lateinit var client: KubernetesClient

    protected fun applyAndVerify(resources: List<HasMetadata>) {
        for (resource in resources) {
            try {
                client.resource(resource).forceConflicts().serverSideApply()
            } catch (e: KubernetesClientException) {
                throw AssertionError(
                    "Failed to apply ${resource.kind}/${resource.metadata?.name}: ${e.message}",
                    e,
                )
            }
        }
    }

    protected fun assertConfigMapExists(
        name: String,
        expectedKey: String,
    ) {
        val cm =
            client
                .configMaps()
                .inNamespace(DEFAULT_NAMESPACE)
                .withName(name)
                .get()
        assertThat(cm).withFailMessage("ConfigMap '$name' not found").isNotNull
        assertThat(cm.data).containsKey(expectedKey)
    }

    protected fun assertServiceExists(name: String) {
        val svc =
            client
                .services()
                .inNamespace(DEFAULT_NAMESPACE)
                .withName(name)
                .get()
        assertThat(svc).withFailMessage("Service '$name' not found").isNotNull
    }

    protected fun assertDeploymentExists(name: String) {
        val dep =
            client
                .apps()
                .deployments()
                .inNamespace(DEFAULT_NAMESPACE)
                .withName(name)
                .get()
        assertThat(dep).withFailMessage("Deployment '$name' not found").isNotNull
    }

    protected fun assertDaemonSetExists(name: String) {
        val ds =
            client
                .apps()
                .daemonSets()
                .inNamespace(DEFAULT_NAMESPACE)
                .withName(name)
                .get()
        assertThat(ds).withFailMessage("DaemonSet '$name' not found").isNotNull
    }

    protected fun assertServiceAccountExists(name: String) {
        val sa =
            client
                .serviceAccounts()
                .inNamespace(DEFAULT_NAMESPACE)
                .withName(name)
                .get()
        assertThat(sa).withFailMessage("ServiceAccount '$name' not found").isNotNull
    }

    protected fun assertClusterRoleExists(name: String) {
        val cr =
            client
                .rbac()
                .clusterRoles()
                .withName(name)
                .get()
        assertThat(cr).withFailMessage("ClusterRole '$name' not found").isNotNull
    }

    protected fun assertClusterRoleBindingExists(name: String) {
        val crb =
            client
                .rbac()
                .clusterRoleBindings()
                .withName(name)
                .get()
        assertThat(crb).withFailMessage("ClusterRoleBinding '$name' not found").isNotNull
    }

    protected fun waitForPvcBound(
        pvcName: String,
        timeoutSeconds: Int,
    ) {
        val deadline = System.currentTimeMillis() + timeoutSeconds * MILLIS_PER_SECOND
        while (System.currentTimeMillis() < deadline) {
            val pvc =
                client
                    .persistentVolumeClaims()
                    .inNamespace(DEFAULT_NAMESPACE)
                    .withName(pvcName)
                    .get()
            if (pvc?.status?.phase == "Bound") return
            Thread.sleep(POLL_INTERVAL_MS)
        }
        val pvc =
            client
                .persistentVolumeClaims()
                .inNamespace(DEFAULT_NAMESPACE)
                .withName(pvcName)
                .get()
        throw AssertionError(
            "PVC '$pvcName' did not bind within ${timeoutSeconds}s. Phase: ${pvc?.status?.phase}\n" +
                clusterDiagnostics(client, DEFAULT_NAMESPACE),
        )
    }

    protected fun waitForPvPhase(
        pvName: String,
        expectedPhase: String,
        timeoutSeconds: Int,
    ) {
        val deadline = System.currentTimeMillis() + timeoutSeconds * MILLIS_PER_SECOND
        while (System.currentTimeMillis() < deadline) {
            val pv = client.persistentVolumes().withName(pvName).get()
            if (pv?.status?.phase == expectedPhase) return
            Thread.sleep(POLL_INTERVAL_MS)
        }
        val pv = client.persistentVolumes().withName(pvName).get()
        throw AssertionError(
            "PV '$pvName' did not reach phase '$expectedPhase' within ${timeoutSeconds}s. Phase: ${pv?.status?.phase}",
        )
    }

    protected fun labelNode(
        nodeName: String,
        labels: Map<String, String>,
    ) = patchNodeLabels(nodeName, labels)

    protected fun unlabelNode(
        nodeName: String,
        keys: List<String>,
    ) = patchNodeLabels(nodeName, keys.associateWith { null })

    /**
     * Sets each label, or removes it when its value is null, with a JSON merge patch. The patch
     * carries no resourceVersion: `edit()` reads the node and patches that version, and a kubelet
     * status update in between made the API server refuse it with 409 Conflict.
     */
    protected fun patchNodeLabels(
        nodeName: String,
        labels: Map<String, String?>,
    ) {
        val patch =
            buildJsonObject {
                putJsonObject("metadata") {
                    putJsonObject("labels") { labels.forEach { (key, value) -> put(key, value) } }
                }
            }
        client.nodes().withName(nodeName).patch(PatchContext.of(PatchType.JSON_MERGE), patch.toString())
    }

    protected fun pvcPhase(pvcName: String): String? =
        client
            .persistentVolumeClaims()
            .inNamespace(DEFAULT_NAMESPACE)
            .withName(pvcName)
            .get()
            ?.status
            ?.phase

    /**
     * A 1Gi ReadWriteOnce claim [name] in [DEFAULT_NAMESPACE] on [storageClass]; with a [kitLabel] it
     * selects only the PVs carrying that kit's label.
     */
    protected fun claim(
        name: String,
        storageClass: String,
        kitLabel: String? = null,
    ): PersistentVolumeClaim =
        PersistentVolumeClaimBuilder()
            .withNewMetadata()
            .withName(name)
            .withNamespace(DEFAULT_NAMESPACE)
            .endMetadata()
            .withNewSpec()
            .withAccessModes("ReadWriteOnce")
            .withStorageClassName(storageClass)
            .apply { kitLabel?.let { withNewSelector().addToMatchLabels(Constants.PV_KIT_LABEL, it).endSelector() } }
            .withNewResources()
            .addToRequests("storage", Quantity("1Gi"))
            .endResources()
            .endSpec()
            .build()

    /** Deletes the claim [name] in [DEFAULT_NAMESPACE]. */
    protected fun deleteClaim(name: String) {
        client
            .persistentVolumeClaims()
            .inNamespace(DEFAULT_NAMESPACE)
            .withName(name)
            .delete()
    }

    /**
     * A claim `data-<kit>-0` selecting [kit]'s PVs, and a pod that consumes it: with a
     * WaitForFirstConsumer class the claim binds only when the scheduler places the pod.
     */
    protected fun createClaimAndConsumer(
        kit: String,
        storageClass: String,
    ) {
        val claimName = "data-$kit-0"
        client.persistentVolumeClaims().resource(claim(claimName, storageClass, kitLabel = kit)).create()
        val pod =
            PodBuilder()
                .withNewMetadata()
                .withName("consumer-$kit")
                .withNamespace(DEFAULT_NAMESPACE)
                .endMetadata()
                .withNewSpec()
                .addNewContainer()
                .withName("pause")
                .withImage(PAUSE_IMAGE)
                // Preloaded into K3s; never pulling makes a missing preload fail fast, not flake.
                .withImagePullPolicy("Never")
                .addNewVolumeMount()
                .withName("data")
                .withMountPath("/data")
                .endVolumeMount()
                .endContainer()
                .addNewVolume()
                .withName("data")
                .withNewPersistentVolumeClaim()
                .withClaimName(claimName)
                .endPersistentVolumeClaim()
                .endVolume()
                .endSpec()
                .build()
        client.pods().resource(pod).create()
    }

    protected fun deleteClaimAndConsumer(kit: String) {
        client
            .pods()
            .inNamespace(DEFAULT_NAMESPACE)
            .withName("consumer-$kit")
            .withGracePeriod(0)
            .delete()
        client
            .persistentVolumeClaims()
            .inNamespace(DEFAULT_NAMESPACE)
            .withName("data-$kit-0")
            .delete()
    }
}

private const val MILLIS_PER_SECOND = 1000L
private const val POLL_INTERVAL_MS = 2000L
