package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.DirectReadWait
import com.rustyrazorblade.easydblab.SharedK3s
import com.rustyrazorblade.easydblab.WorkspaceK8s
import com.rustyrazorblade.easydblab.events.EventBus
import io.fabric8.kubernetes.api.model.ConfigMap
import io.fabric8.kubernetes.api.model.ConfigMapBuilder
import io.fabric8.kubernetes.api.model.HasMetadata
import io.fabric8.kubernetes.api.model.ObjectMeta
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder
import io.fabric8.kubernetes.api.model.PersistentVolumeClaim
import io.fabric8.kubernetes.api.model.PersistentVolumeClaimBuilder
import io.fabric8.kubernetes.api.model.PodTemplateSpec
import io.fabric8.kubernetes.api.model.PodTemplateSpecBuilder
import io.fabric8.kubernetes.api.model.Quantity
import io.fabric8.kubernetes.api.model.Secret
import io.fabric8.kubernetes.api.model.SecretBuilder
import io.fabric8.kubernetes.api.model.Service
import io.fabric8.kubernetes.api.model.ServiceBuilder
import io.fabric8.kubernetes.api.model.apps.Deployment
import io.fabric8.kubernetes.api.model.apps.DeploymentBuilder
import io.fabric8.kubernetes.api.model.apps.StatefulSet
import io.fabric8.kubernetes.api.model.apps.StatefulSetBuilder
import io.fabric8.kubernetes.client.KubernetesClient
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.time.Duration

/**
 * Proves [DefaultK8sNamespaceOperations.deleteResourcesByLabel] against a real K3s cluster: it deletes
 * every StatefulSet, Deployment, Service, ConfigMap, Secret and PVC whose label value is in the list,
 * and leaves a resource of each kind whose value is not.
 *
 * The six kinds share one delete helper, so each kind is a row of [kinds]. Workloads run zero replicas,
 * so no pod or image is involved.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DeleteResourcesByLabelIntegrationTest {
    companion object {
        private const val NAMESPACE = "delete-by-label"
        private const val LABEL = "easydblab/test-app"
        private val DELETED_VALUES = listOf("alpha", "beta")
        private const val KEPT_VALUE = "gamma"
        private const val SERVICE_PORT = 80
        private val GONE_TIMEOUT: Duration = Duration.ofSeconds(60)
    }

    /** One resource kind: its fabric8 class, and how to build one with a label value. */
    private class Kind(
        val type: Class<out HasMetadata>,
        val build: (ObjectMeta) -> HasMetadata,
    ) {
        val name: String = type.simpleName

        /** The names of this kind's resources in [NAMESPACE]. */
        fun names(client: KubernetesClient): List<String> =
            client
                .resources(type)
                .inNamespace(NAMESPACE)
                .list()
                .items
                .map { it.metadata.name }
    }

    private lateinit var client: KubernetesClient
    private lateinit var ops: DefaultK8sNamespaceOperations

    private val kinds =
        listOf(
            Kind(
                StatefulSet::class.java,
                { meta ->
                    StatefulSetBuilder()
                        .withMetadata(meta)
                        .withNewSpec()
                        .withReplicas(0)
                        .withServiceName(meta.name)
                        .withNewSelector()
                        .addToMatchLabels("app", meta.name)
                        .endSelector()
                        .withTemplate(template(meta.name))
                        .endSpec()
                        .build()
                },
            ),
            Kind(
                Deployment::class.java,
                { meta ->
                    DeploymentBuilder()
                        .withMetadata(meta)
                        .withNewSpec()
                        .withReplicas(0)
                        .withNewSelector()
                        .addToMatchLabels("app", meta.name)
                        .endSelector()
                        .withTemplate(template(meta.name))
                        .endSpec()
                        .build()
                },
            ),
            Kind(
                Service::class.java,
                { meta ->
                    ServiceBuilder()
                        .withMetadata(meta)
                        .withNewSpec()
                        .addNewPort()
                        .withPort(SERVICE_PORT)
                        .endPort()
                        .endSpec()
                        .build()
                },
            ),
            Kind(
                ConfigMap::class.java,
                { meta -> ConfigMapBuilder().withMetadata(meta).addToData("k", "v").build() },
            ),
            Kind(
                Secret::class.java,
                { meta -> SecretBuilder().withMetadata(meta).addToStringData("k", "v").build() },
            ),
            Kind(
                PersistentVolumeClaim::class.java,
                { meta ->
                    PersistentVolumeClaimBuilder()
                        .withMetadata(meta)
                        .withNewSpec()
                        .withAccessModes("ReadWriteOnce")
                        .withNewResources()
                        .addToRequests("storage", Quantity("1Mi"))
                        .endResources()
                        .endSpec()
                        .build()
                },
            ),
        )

    @BeforeAll
    fun setup() {
        SharedK3s.createNamespace(NAMESPACE)
        client = SharedK3s.client()
        // Each operation closes the client it is handed, so every call gets a fresh one.
        ops = DefaultK8sNamespaceOperations(WorkspaceK8s.provider(SharedK3s.kubeConfigYaml()), EventBus())
    }

    @AfterAll
    fun tearDown() {
        client.namespaces().withName(NAMESPACE).delete()
        client.close()
    }

    @Test
    fun `deletes every kind whose label value is listed and keeps the one whose value is not`() {
        val all = DELETED_VALUES + KEPT_VALUE
        kinds.forEach { kind ->
            all.forEach { value -> client.resource(kind.build(meta(resourceName(kind, value), value))).create() }
        }
        // The control: every resource exists before the delete, so their absence after it is the delete's.
        kinds.forEach { kind ->
            assertThat(kind.names(client)).`as`(kind.name).containsAll(all.map { resourceName(kind, it) })
        }

        ops.deleteResourcesByLabel(NAMESPACE, LABEL, DELETED_VALUES).getOrThrow()

        val remaining =
            DirectReadWait.await(
                what = "the listed resources are gone",
                timeout = GONE_TIMEOUT,
                describe = { it.toString() },
                done = { present -> kinds.none { kind -> DELETED_VALUES.any { resourceName(kind, it) in present.getValue(kind.name) } } },
                read = { kinds.associate { it.name to it.names(client) } },
            )
        kinds.forEach { kind ->
            assertThat(remaining.getValue(kind.name)).`as`(kind.name).contains(resourceName(kind, KEPT_VALUE))
        }
    }

    private fun resourceName(
        kind: Kind,
        value: String,
    ): String = "${kind.name.lowercase()}-$value"

    private fun meta(
        name: String,
        value: String,
    ): ObjectMeta =
        ObjectMetaBuilder()
            .withName(name)
            .withNamespace(NAMESPACE)
            .addToLabels(LABEL, value)
            .build()

    private fun template(app: String): PodTemplateSpec =
        PodTemplateSpecBuilder()
            .withNewMetadata()
            .addToLabels("app", app)
            .endMetadata()
            .withNewSpec()
            .addNewContainer()
            .withName("main")
            .withImage(SharedK3s.BUSYBOX_IMAGE)
            .withImagePullPolicy("Never")
            .endContainer()
            .endSpec()
            .build()
}
