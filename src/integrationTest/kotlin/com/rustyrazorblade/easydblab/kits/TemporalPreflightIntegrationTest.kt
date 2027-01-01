package com.rustyrazorblade.easydblab.kits

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.SharedK3s
import com.rustyrazorblade.easydblab.awsStateFormat
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.services.requireInstallableKitName
import com.rustyrazorblade.easydblab.services.withKitName
import io.fabric8.kubernetes.api.model.HasMetadata
import io.fabric8.kubernetes.api.model.Service
import io.fabric8.kubernetes.api.model.ServiceBuilder
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.testcontainers.containers.Container
import java.io.File

/**
 * Runs the Temporal kit's own `lib/preflight.sh` in the shared K3s container, with its real
 * kubectl and API server, and checks the refusals `start` relies on: an instance name too long for
 * the frontend Service, a fixed NodePort that another Service holds, and a Service listing that
 * fails.  Each case creates its
 * Services in `default` and deletes them after, so the ports are free for the next case.
 *
 * The script is POSIX sh, so the container's busybox sh runs the same file the kit runner's bash
 * runs.
 */
class TemporalPreflightIntegrationTest : BaseKoinTest() {
    private val kit by lazy {
        BuiltinKitFixture(
            "temporal",
            TemplateService(ClusterStateManager(File(tempDir, "state.json"), awsStateFormat())),
        )
    }

    private val created = mutableListOf<HasMetadata>()

    @AfterEach
    fun deleteServices() {
        SharedK3s.client().use { client -> created.forEach { client.resource(it).delete() } }
        created.clear()
    }

    /** The kit's NodePort Services for [instance], interpolated as the manifest step does. */
    private fun nodePortServices(instance: String): List<Service> =
        parseManifests(withKitName(kit.resource(MANIFEST), instance)).filterIsInstance<Service>()

    private fun create(service: Service) {
        SharedK3s.client().use { client -> client.resource(service).create() }
        created += service
    }

    /** A NodePort Service in `default` on [nodePort], with the kit label [kit] when it is set. */
    private fun foreignService(
        name: String,
        nodePort: Int,
        kit: String?,
    ): Service =
        ServiceBuilder()
            .withNewMetadata()
            .withName(name)
            .withNamespace("default")
            .apply { if (kit != null) addToLabels(KIT_LABEL, kit) }
            .endMetadata()
            .withNewSpec()
            .withType("NodePort")
            .addToSelector("app", name)
            .addNewPort()
            .withPort(SERVICE_PORT)
            .withNodePort(nodePort)
            .endPort()
            .endSpec()
            .build()

    /**
     * Writes the script and the manifest into the K3s container, then runs the script as
     * [instance].  A [kubeconfig] path replaces the container's own kubeconfig for kubectl.
     */
    private fun preflight(
        instance: String,
        kubeconfig: String = K3S_KUBECONFIG,
    ): Container.ExecResult {
        val write =
            SharedK3s.exec(
                "sh",
                "-c",
                "mkdir -p $WORK_DIR/lib && printf '%s' \"\$1\" > $WORK_DIR/lib/preflight.sh && " +
                    "printf '%s' \"\$2\" > $WORK_DIR/$MANIFEST",
                "sh",
                kit.resource("lib/preflight.sh"),
                kit.resource(MANIFEST),
            )
        check(write.exitCode == 0) { "writing the kit files failed: ${write.stderr}" }
        return SharedK3s.exec(
            "env",
            "KIT_NAME=$instance",
            "KUBECONFIG=$kubeconfig",
            "sh",
            "-c",
            "cd $WORK_DIR && sh lib/preflight.sh",
        )
    }

    @Test
    fun `a failed Service listing stops with a message`() {
        // No kubeconfig at this path, so kubectl falls back to localhost:8080, where no API server listens.
        val result = preflight("temporal-postgres", kubeconfig = "/nonexistent/kubeconfig")

        assertThat(result.exitCode).isEqualTo(1)
        assertThat(result.stderr)
            .contains("Could not list the cluster's Services to check the Temporal NodePorts 30733 30808")
    }

    @Test
    fun `a free cluster passes`() {
        val result = preflight("temporal-postgres")

        assertThat(result.exitCode).describedAs(result.stderr).isZero()
        assertThat(result.stdout).contains("NodePorts 30733 30808 are free")
    }

    @Test
    fun `the instance's own Services from an earlier start are not a clash`() {
        nodePortServices("temporal-postgres").forEach(::create)

        val result = preflight("temporal-postgres")

        assertThat(result.exitCode).describedAs(result.stderr).isZero()
    }

    @Test
    fun `another Temporal instance on the frontend NodePort is named`() {
        nodePortServices("temporal-cassandra").forEach(::create)

        val result = preflight("temporal-postgres")

        assertThat(result.exitCode).isEqualTo(1)
        assertThat(result.stderr)
            .contains("Kit instance 'temporal-postgres' needs NodePort 30733")
            .contains("Service default/temporal-cassandra-frontend-np of kit instance 'temporal-cassandra'")
            .contains("stop 'temporal-cassandra' first")
    }

    @Test
    fun `a Service of no kit on the web NodePort is named`() {
        create(foreignService("someone-web", WEB_NODE_PORT, kit = null))

        val result = preflight("temporal-postgres")

        assertThat(result.exitCode).isEqualTo(1)
        assertThat(result.stderr)
            .contains("needs NodePort 30808, which Service default/someone-web already uses")
            .doesNotContain("of kit instance")
    }

    /**
     * `kit install` allows an instance name of up to 53 characters, the helm release limit, but
     * `<name>-frontend-np` must fit in a Service name's 63, so a 52-character name is refused.
     */
    @Test
    fun `a name too long for the frontend Service is refused`() {
        val instance = "t" + "a".repeat(MAX_NAME_LENGTH)
        // Install accepts it, so only the preflight stands between it and a late manifest failure.
        assertThat(requireInstallableKitName(instance)).isEqualTo(instance)

        val result = preflight(instance)

        assertThat(result.exitCode).isEqualTo(1)
        assertThat(result.stderr)
            .contains("Kit instance name '$instance' is too long for Temporal")
            .contains("at most $MAX_NAME_LENGTH characters")
    }

    @Test
    fun `the longest valid name passes`() {
        val result = preflight("t" + "a".repeat(MAX_NAME_LENGTH - 1))

        assertThat(result.exitCode).describedAs(result.stderr).isZero()
    }

    companion object {
        private const val MANIFEST = "temporal-nodeport.yaml"
        private const val KIT_LABEL = "easydblab/kit"
        private const val WORK_DIR = "/tmp/temporal-preflight"
        private const val WEB_NODE_PORT = 30808
        private const val SERVICE_PORT = 8080

        /** The kubeconfig K3s writes for its own kubectl. */
        private const val K3S_KUBECONFIG = "/etc/rancher/k3s/k3s.yaml"

        /** 63, a Service name's limit, less `-frontend-np`. */
        private const val MAX_NAME_LENGTH = 51
    }
}
