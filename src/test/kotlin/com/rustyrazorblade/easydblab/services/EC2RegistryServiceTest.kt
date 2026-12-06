package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.configuration.Host
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.providers.ssh.RemoteOperationsService
import com.rustyrazorblade.easydblab.ssh.Response
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.koin.test.get
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * [EC2RegistryService] moves the registry certificate from the control node through the object
 * store to every node. SSH is a mock that records what reaches each node's files and commands; the
 * store is [InMemoryObjectStore], so the tests assert on what it holds.
 */
class EC2RegistryServiceTest : BaseKoinTest() {
    private val controlHost = Host(public = "54.0.0.1", private = "10.0.1.100", alias = "control0", availabilityZone = "us-west-2a")
    private val workerHost = Host(public = "54.0.0.2", private = "10.0.1.5", alias = "db0", availabilityZone = "us-west-2a")
    private val bucket = "account-bucket"
    private val certBytes = "-----BEGIN CERTIFICATE-----\nfixture\n-----END CERTIFICATE-----\n".toByteArray()
    private val certPath = ClusterStoragePath.root(bucket).resolve(Constants.Registry.CERT_STORE_KEY)

    /** Where a node's containerd finds the registry's CA certificate. */
    private val nodeCa = "${Constants.Registry.NODE_CERTS_DIR}/${controlHost.private}:${Constants.Registry.PORT}/ca.crt"

    /** The [n]th worker node, each with its own alias and address. */
    private fun node(n: Int): Host = workerHost.copy(alias = "db$n", private = "10.0.1.${n + 10}")

    private val store = CountingObjectStore(InMemoryObjectStore())

    /** Each host's commands, in order. */
    private val commands = Collections.synchronizedList(mutableListOf<Pair<String, String>>())

    /** The bytes each upload staged, keyed by the staging path, so an install can be read back. */
    private val uploads = Collections.synchronizedMap(mutableMapOf<String, ByteArray>())

    /** The remote path each staged file was moved to, with its bytes. */
    private val installed = Collections.synchronizedMap(mutableMapOf<Pair<String, String>, ByteArray>())

    private lateinit var remoteOps: RemoteOperationsService
    private lateinit var registryService: RegistryService

    @BeforeEach
    fun setup() {
        remoteOps =
            mock {
                on { executeRemotely(any(), any(), any(), any()) } doAnswer { invocation ->
                    val host = invocation.getArgument<Host>(0)
                    val command = invocation.getArgument<String>(1)
                    commands.add(host.alias to command)
                    recordInstall(host, command)
                    Response(text = "", stderr = "")
                }
                on { upload(any(), any(), any(), anyOrNull()) } doAnswer { invocation ->
                    uploads[invocation.getArgument<String>(2)] = Files.readAllBytes(invocation.getArgument<Path>(1))
                }
                on { download(any(), any(), any()) } doAnswer { invocation ->
                    check(invocation.getArgument<String>(1) == "${Constants.Registry.CERT_DIR}/registry.crt") {
                        "downloaded ${invocation.getArgument<String>(1)}"
                    }
                    Files.write(invocation.getArgument<Path>(2), certBytes)
                    Unit
                }
            }
        registryService = EC2RegistryService(remoteOps, get<EventBus>(), ObjectStoreFiles(store, get()))
    }

    /** Records a `sudo mv <staged> <target>` from [installFile] as the staged bytes landing at the target. */
    private fun recordInstall(
        host: Host,
        command: String,
    ) {
        val move = MOVE.find(command) ?: return
        val (staged, target) = move.destructured
        uploads[staged]?.let { installed[host.alias to target] = it }
    }

    @Test
    fun `the certificate generated on the control node is stored in the bucket`() {
        registryService.generateAndUploadCert(controlHost, bucket)

        assertThat(store.get(certPath)).isEqualTo(certBytes)
        assertThat(commands).anySatisfy { (alias, command) ->
            assertThat(alias).isEqualTo("control0")
            assertThat(command).startsWith("bash /tmp/generate_registry_cert.sh")
            assertThat(command).contains(controlHost.private, Constants.Registry.CERT_DIR)
        }
    }

    @Test
    fun `a node receives the stored certificate as containerd's CA for the registry, then runs the script`() {
        store.put(certBytes, certPath, "application/x-pem-file")

        registryService.configureTlsOnNode(workerHost, controlHost.private, bucket)

        val certDir = "${Constants.Registry.NODE_CERTS_DIR}/${controlHost.private}:${Constants.Registry.PORT}"
        assertThat(installed[workerHost.alias to "$certDir/ca.crt"]).isEqualTo(certBytes)
        val nodeCommands = commands.filter { it.first == workerHost.alias }.map { it.second }
        val installAt = nodeCommands.indexOfFirst { "$certDir/ca.crt" in it }
        val scriptAt = nodeCommands.indexOfFirst { it.startsWith("bash /tmp/configure_registry_tls.sh") }
        assertThat(installAt).isNotNegative()
        assertThat(scriptAt).isGreaterThan(installAt)
        assertThat(nodeCommands[scriptAt]).contains(controlHost.private, Constants.Registry.PORT.toString())
    }

    @Test
    fun `a node fails before running the script when the bucket holds no certificate`() {
        assertThatThrownBy { registryService.configureTlsOnNode(workerHost, controlHost.private, bucket) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(Constants.Registry.CERT_STORE_KEY)

        assertThat(commands.map { it.second }).noneMatch { it.startsWith("bash /tmp/configure_registry_tls.sh") }
    }

    @Test
    fun `the certificate a node installs is the one the control node generated`() {
        registryService.generateAndUploadCert(controlHost, bucket)
        registryService.configureTlsOnNode(workerHost, controlHost.private, bucket)

        assertThat(installed[workerHost.alias to nodeCa]).isEqualTo(certBytes)
    }

    @Test
    fun `the certificate is read from the store once, however many nodes install it`() {
        val otherNode = workerHost.copy(alias = "db1", private = "10.0.1.6")
        store.put(certBytes, certPath, "application/x-pem-file")
        registryService.configureTlsOnNode(workerHost, controlHost.private, bucket)

        store.delete(certPath)
        registryService.configureTlsOnNode(otherNode, controlHost.private, bucket)

        assertThat(installed[otherNode.alias to nodeCa]).isEqualTo(certBytes)
    }

    @Test
    fun `a node that found no certificate does not stop a later node from reading it`() {
        assertThatThrownBy { registryService.configureTlsOnNode(workerHost, controlHost.private, bucket) }
        store.put(certBytes, certPath, "application/x-pem-file")

        registryService.configureTlsOnNode(workerHost, controlHost.private, bucket)

        assertThat(installed[workerHost.alias to nodeCa]).isEqualTo(certBytes)
    }

    @ParameterizedTest(name = "{0} nodes, uploaded in this instance: {1}, store reads: {2}")
    @CsvSource("1, false, 1", "4, false, 1", "4, true, 0")
    fun `one instance reads the certificate from the store at most once per bucket`(
        nodes: Int,
        uploadedHere: Boolean,
        expectedReads: Int,
    ) {
        if (uploadedHere) registryService.generateAndUploadCert(controlHost, bucket) else store.put(certBytes, certPath, PEM)

        (0 until nodes).forEach { registryService.configureTlsOnNode(node(it), controlHost.private, bucket) }

        assertThat(store.reads.get()).isEqualTo(expectedReads)
        (0 until nodes).forEach { assertThat(installed[node(it).alias to nodeCa]).isEqualTo(certBytes) }
    }

    @Test
    fun `a failed read is not kept, so the next node reads the store again`() {
        assertThatThrownBy { registryService.configureTlsOnNode(node(0), controlHost.private, bucket) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(Constants.Registry.CERT_STORE_KEY)
        store.put(certBytes, certPath, PEM)

        registryService.configureTlsOnNode(node(1), controlHost.private, bucket)
        registryService.configureTlsOnNode(node(2), controlHost.private, bucket)

        assertThat(store.reads.get()).isEqualTo(2)
        assertThat(installed[node(1).alias to nodeCa]).isEqualTo(certBytes)
    }

    /**
     * The first read waits until a second node's read has started. A read made under a lock the
     * second node also needs (the bin lock of `ConcurrentHashMap.computeIfAbsent`, which pins a
     * virtual thread) never sees the second read start, so the wait times out.
     */
    @Test
    fun `a node's store read does not hold up another node's read`() {
        store.put(certBytes, certPath, PEM)
        val secondReadStarted = CountDownLatch(2)
        store.afterRead = {
            secondReadStarted.countDown()
            check(secondReadStarted.await(READ_WAIT_SECONDS, TimeUnit.SECONDS)) { "a read waited for another to finish" }
        }
        val failures = Collections.synchronizedList(mutableListOf<Throwable>())

        val threads =
            (0 until 2).map { n ->
                Thread.ofVirtual().start {
                    runCatching { registryService.configureTlsOnNode(node(n), controlHost.private, bucket) }
                        .onFailure { failures.add(it) }
                }
            }
        threads.forEach { it.join() }

        assertThat(failures).isEmpty()
        (0 until 2).forEach { assertThat(installed[node(it).alias to nodeCa]).isEqualTo(certBytes) }
    }

    /**
     * A node's read returns an older certificate only after the control node has uploaded a new
     * one. The cache keeps the uploaded bytes, so that node and every later one install the new
     * certificate, never the stale read.
     */
    @Test
    fun `a read that finishes after an upload does not replace the uploaded certificate`() {
        val staleBytes = "-----BEGIN CERTIFICATE-----\nstale\n-----END CERTIFICATE-----\n".toByteArray()
        store.put(staleBytes, certPath, PEM)
        store.afterRead = {
            store.afterRead = {}
            registryService.generateAndUploadCert(controlHost, bucket)
        }

        registryService.configureTlsOnNode(node(0), controlHost.private, bucket)
        registryService.configureTlsOnNode(node(1), controlHost.private, bucket)

        (0 until 2).forEach { assertThat(installed[node(it).alias to nodeCa]).isEqualTo(certBytes) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["generate_registry_cert.sh", "configure_registry_tls.sh"])
    fun `no registry script calls a cloud CLI`(script: String) {
        val content =
            checkNotNull(javaClass.getResource("/com/rustyrazorblade/easydblab/commands/$script")) { "no $script" }.readText()

        assertThat(content).doesNotContain("aws ", "s3://", "gsutil", "az storage")
    }

    /**
     * An [ObjectStore] that counts the reads of an object's content and runs [afterRead] once each
     * has its bytes and before it returns them, so a test can see how often the service went to
     * the store and hold a read open.
     */
    private class CountingObjectStore(
        private val store: ObjectStore,
    ) : ObjectStore by store {
        val reads = AtomicInteger()

        @Volatile
        var afterRead: () -> Unit = {}

        override fun get(remotePath: ClusterStoragePath): ByteArray {
            reads.incrementAndGet()
            return store.get(remotePath).also { afterRead() }
        }
    }

    private companion object {
        const val PEM = "application/x-pem-file"
        const val READ_WAIT_SECONDS = 5L
        val MOVE = Regex("""sudo mv (\S+) (\S+) \|\|""")
    }
}
