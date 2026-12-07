package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.SharedLocalStack
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.configuration.Host
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.KitStoreLocations
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.configuration.aws.FlatInitConfigModule
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.providers.ssh.RemoteOperationsService
import com.rustyrazorblade.easydblab.proxy.ToolWrapperInstaller
import com.rustyrazorblade.easydblab.services.EC2RegistryService
import com.rustyrazorblade.easydblab.services.HelmService
import com.rustyrazorblade.easydblab.services.HostOperationsService
import com.rustyrazorblade.easydblab.services.InstallStep
import com.rustyrazorblade.easydblab.services.K8sService
import com.rustyrazorblade.easydblab.services.KitProcessEnvironment
import com.rustyrazorblade.easydblab.services.KubectlService
import com.rustyrazorblade.easydblab.services.NodeCommandFanOut
import com.rustyrazorblade.easydblab.services.ObjectStoreFiles
import com.rustyrazorblade.easydblab.services.StepExecutionContext
import com.rustyrazorblade.easydblab.services.StoreObjectExistsException
import com.rustyrazorblade.easydblab.services.WorkloadStepExecutor
import com.rustyrazorblade.easydblab.ssh.Response
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import software.amazon.awssdk.services.s3.S3Client
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections

/**
 * The kit storage contract's object store paths against real S3 (LocalStack): a `store-absent`
 * step reads the kit's backup location through [S3ObjectStore], and the registry's CA certificate
 * reaches a node byte for byte through the store. The unit tier covers both over the in-memory
 * store; this proves the S3 adapter's existence check and transfers behave the same way.
 *
 * Uses the JVM-wide [SharedLocalStack] S3 backend, with a bucket of its own.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class KitStoreS3IntegrationTest {
    private companion object {
        const val ACCOUNT_BUCKET = "kitstore-it-account"
        const val KIT = "testdb"
    }

    private lateinit var s3Client: S3Client
    private lateinit var files: ObjectStoreFiles

    @BeforeAll
    fun setupClients() {
        s3Client = SharedLocalStack.s3Client()
        SharedLocalStack.createBucketIfMissing(s3Client, ACCOUNT_BUCKET)
        files = ObjectStoreFiles(S3ObjectStore(s3Client), EventBus())
    }

    @Test
    fun `a store-absent step passes for a new backup name and fails for one S3 already holds`(
        @TempDir workspace: File,
    ) {
        val state =
            ClusterState(name = "lab", s3Bucket = ACCOUNT_BUCKET, initConfig = InitConfig(target = AwsInitConfig(), region = "us-east-1"))
        val executor =
            WorkloadStepExecutor(
                k8sService = mock<K8sService>(),
                helmService = mock<HelmService>(),
                kubectlService = mock<KubectlService>(),
                nodeCommands =
                    NodeCommandFanOut(
                        mock<RemoteOperationsService>(),
                        HostOperationsService(ClusterStateManager(File(workspace, CLUSTER_STATE), FlatInitConfigModule())),
                    ),
                eventBus = EventBus(),
                kitProcessEnvironment = KitProcessEnvironment(ToolWrapperInstaller()),
                objectStore = files,
            )
        val step = InstallStep.StoreAbsent(path = "\${BACKUP_NAME}/.backup", hint = "Pick another name.")
        val taken = KitStoreLocations.of(state, KIT).backups.resolve("taken/.backup")
        files.put(ByteArray(1), taken, "application/octet-stream")

        fun check(name: String): Result<Unit> =
            executor.execute(
                steps = listOf(step),
                phase = "backup",
                context = StepExecutionContext(KIT, state, mapOf("BACKUP_NAME" to name), workspace, workspace),
            )

        assertThat(check("fresh").isSuccess).isTrue()
        val error = check("taken").exceptionOrNull()
        assertThat(error).isInstanceOf(StoreObjectExistsException::class.java)
        assertThat((error as StoreObjectExistsException).uri).isEqualTo("s3://$ACCOUNT_BUCKET/$KIT-backups/taken/.backup")
    }

    @Test
    fun `a node installs the exact certificate the control node stored in S3`() {
        val certBytes = "-----BEGIN CERTIFICATE-----\nlocalstack\n-----END CERTIFICATE-----\n".toByteArray()
        val control = Host(public = "54.0.0.1", private = "10.0.1.100", alias = "control0", availabilityZone = "us-east-1a")
        val node = Host(public = "54.0.0.2", private = "10.0.1.5", alias = "db0", availabilityZone = "us-east-1a")
        val uploaded = Collections.synchronizedMap(mutableMapOf<String, ByteArray>())
        val remoteOps =
            mock<RemoteOperationsService> {
                on { executeRemotely(any(), any(), any(), any()) } doReturn Response(text = "", stderr = "")
                on { download(any(), any(), any()) } doAnswer { invocation ->
                    Files.write(invocation.getArgument<Path>(2), certBytes)
                    Unit
                }
                on { upload(any(), any(), any(), anyOrNull()) } doAnswer { invocation ->
                    uploaded[invocation.getArgument<String>(2)] = Files.readAllBytes(invocation.getArgument<Path>(1))
                }
            }

        EC2RegistryService(remoteOps, EventBus(), files).generateAndUploadCert(control, ACCOUNT_BUCKET)
        // A second instance has nothing kept from the upload, so it must read the certificate from S3.
        EC2RegistryService(remoteOps, EventBus(), files).configureTlsOnNode(node, control.private, ACCOUNT_BUCKET)

        val stored = ClusterStoragePath.root(ACCOUNT_BUCKET).resolve(Constants.Registry.CERT_STORE_KEY)
        assertThat(files.get(stored)).isEqualTo(certBytes)
        assertThat(uploaded.filterKeys { it.endsWith("-ca.crt") }.values).singleElement().isEqualTo(certBytes)
    }
}
