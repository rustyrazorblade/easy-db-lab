package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.shellQuote
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.configuration.Host
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.providers.ssh.RemoteOperationsService
import com.rustyrazorblade.easydblab.providers.ssh.installFile
import io.github.oshai.kotlinlogging.KotlinLogging
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * The [RegistryService] for nodes the CLI reaches over SSH.
 *
 * It generates a self-signed TLS certificate on the control node, copies it to the cluster's
 * object store through [objectStore], and installs it on each node from there, so every node
 * trusts the registry. The CLI moves the certificate itself; no node needs a cloud's CLI or
 * storage credentials for it. One instance reads the certificate from the store once per bucket
 * (a bring-up shares one instance across its nodes); a failed read is not kept, so the next node
 * reads again.
 *
 * @property remoteOps runs the scripts and moves the certificate to and from the nodes
 * @property objectStore holds the certificate between the control node and the other nodes
 */
class EC2RegistryService(
    private val remoteOps: RemoteOperationsService,
    private val eventBus: EventBus,
    private val objectStore: ObjectStoreFiles,
) : RegistryService {
    private val log = KotlinLogging.logger {}

    /** The CA certificate's bytes per bucket, read from the store once or kept from the upload. */
    private val certificates = ConcurrentHashMap<String, ByteArray>()

    companion object {
        private const val GENERATE_CERT_SCRIPT = "generate_registry_cert.sh"
        private const val CONFIGURE_TLS_SCRIPT = "configure_registry_tls.sh"
        private const val REMOTE_SCRIPT_DIR = "/tmp"
        private const val CERT_FILE = "registry.crt"
        private const val CA_FILE = "ca.crt"
        private const val CERT_MODE = "0644"
    }

    /**
     * Generates a self-signed TLS certificate on the control node and stores it in [bucket].
     *
     * The certificate names the control node's private IP as both the Common Name and the Subject
     * Alternative Name, and is valid for 365 days.
     *
     * @param controlHost the control node, where the certificate is generated
     * @param bucket the bucket or container the certificate is stored in
     */
    override fun generateAndUploadCert(
        controlHost: Host,
        bucket: String,
    ) {
        eventBus.emit(Event.Registry.CertGenerating(controlHost.alias))

        val certDir = Constants.Registry.CERT_DIR
        val scriptPath = installScript(controlHost, GENERATE_CERT_SCRIPT)
        remoteOps.executeRemotely(
            controlHost,
            "bash $scriptPath ${controlHost.private.shellQuote()} ${certDir.shellQuote()}",
        )
        log.info { "Generated TLS certificate on ${controlHost.alias}" }

        withTempCert { local ->
            remoteOps.download(controlHost, "$certDir/$CERT_FILE", local)
            objectStore.uploadFile(local.toFile(), certPath(bucket), showProgress = false)
            certificates[bucket] = Files.readAllBytes(local)
        }
        eventBus.emit(Event.Registry.CertUploaded)
        log.info { "Stored the registry certificate at ${objectStore.uriOf(certPath(bucket))}" }
    }

    /**
     * Configures containerd and K3s on [host] to trust the registry's TLS certificate.
     *
     * Installs the CA certificate from [bucket] in containerd's certificate directory for the
     * registry, then writes containerd's `hosts.toml` and K3s's `registries.yaml` with the HTTPS
     * endpoint. Restarts containerd if it is running.
     *
     * @param host the node to configure
     * @param registryHost the private IP address of the registry (the control node)
     * @param bucket the bucket or container holding the CA certificate
     */
    override fun configureTlsOnNode(
        host: Host,
        registryHost: String,
        bucket: String,
    ) {
        eventBus.emit(Event.Registry.TlsConfiguring(host.alias))

        val registryPort = Constants.Registry.PORT
        val nodeCertDir = "${Constants.Registry.NODE_CERTS_DIR}/$registryHost:$registryPort"
        withTempCert { local ->
            Files.write(local, certificate(bucket))
            remoteOps.executeRemotely(host, "sudo mkdir -p ${nodeCertDir.shellQuote()}", output = false)
            remoteOps.installFile(host, local, "$nodeCertDir/$CA_FILE", CERT_MODE)
        }

        val scriptPath = installScript(host, CONFIGURE_TLS_SCRIPT)
        remoteOps.executeRemotely(
            host,
            "bash $scriptPath ${registryHost.shellQuote()} ${registryPort.toString().shellQuote()}",
        )

        log.info { "Configured containerd and K3s on ${host.alias} to trust registry at $registryHost:$registryPort" }
    }

    /**
     * The CA certificate for [bucket], read from the store when this instance holds none yet.
     *
     * The read runs outside any lock: `computeIfAbsent` would hold a `synchronized` bin lock
     * across it and pin a bring-up's virtual thread. Two nodes that miss at once both read, which
     * is harmless; the first value kept wins, so a read that ends after an upload cannot replace
     * the uploaded bytes, and every node of this instance installs the same certificate. A read
     * that throws stores nothing, so the next node reads again.
     */
    private fun certificate(bucket: String): ByteArray =
        certificates[bucket]
            ?: objectStore.get(certPath(bucket)).let { certificates.putIfAbsent(bucket, it) ?: it }

    private fun certPath(bucket: String): ClusterStoragePath = ClusterStoragePath.root(bucket).resolve(Constants.Registry.CERT_STORE_KEY)

    /** Runs [block] with a temporary local file for the certificate, deleted afterwards. */
    private fun withTempCert(block: (Path) -> Unit) {
        val local = Files.createTempFile("edl-registry-", ".crt")
        try {
            block(local)
        } finally {
            Files.deleteIfExists(local)
        }
    }

    /**
     * Installs a script from resources on the remote host.
     *
     * @param host The host to install on
     * @param scriptName The name of the script in resources
     * @return The remote path of the installed script
     */
    private fun installScript(
        host: Host,
        scriptName: String,
    ): String {
        val remotePath = "$REMOTE_SCRIPT_DIR/$scriptName"
        remoteOps.installFile(host, "/com/rustyrazorblade/easydblab/commands/$scriptName", remotePath, "0755")
        return remotePath
    }
}
