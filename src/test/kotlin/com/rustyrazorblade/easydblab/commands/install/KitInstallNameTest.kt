package com.rustyrazorblade.easydblab.commands.install

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.configuration.kitTemplateVariables
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.OutputHandler
import com.rustyrazorblade.easydblab.services.CommandFailureReporter
import com.rustyrazorblade.easydblab.services.InstallTemplateResolver
import com.rustyrazorblade.easydblab.services.KitArgSpec
import com.rustyrazorblade.easydblab.services.KitConfig
import com.rustyrazorblade.easydblab.services.KitEndpoint
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.test.get
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.File

/**
 * `kit install` refuses an instance name that a kit could not run under: a reserved datastore name,
 * or a name that is not a DNS-1123 label of at most 53 characters, which K8s and Helm refuse late.
 * Each refusal happens before anything is written.
 */
class KitInstallNameTest : BaseKoinTest() {
    private val mockResolver: InstallTemplateResolver = mock()

    @TempDir
    lateinit var templateDir: File

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single { TemplateService(get()) }
                single<InstallTemplateResolver> { mockResolver }
            },
        )

    private val clusterState =
        ClusterState(
            name = "test-cluster",
            s3Bucket = "test-bucket",
            initConfig = InitConfig(target = AwsInitConfig(), name = "test-cluster"),
            target = TestProfiles.awsTarget(),
            hosts = mapOf(ServerType.Control to listOf(ClusterHost("1.2.3.4", "10.0.0.1", "control0", "us-west-2a", "i-ctrl"))),
        )

    private lateinit var factory: KitInstallCommandFactory
    private lateinit var source: InstallTemplateResolver.TemplateSource.Directory
    private lateinit var workingDir: File

    @BeforeEach
    fun setup() {
        workingDir = get<Context>().workingDirectory
        get<ClusterStateManager>().replace(clusterState)
        whenever(mockResolver.listTemplateFiles(any())).thenReturn(emptyList())
        whenever(mockResolver.readInstallYamlContent(any())).thenReturn(null)
        val templateVars =
            kitTemplateVariables(
                state = clusterState,
                workspace = workingDir,
                kitName = "",
                storageSize = "",
                kitStore = get(),
            ).toMap()
        factory = KitInstallCommandFactory(templateVars)
        source = InstallTemplateResolver.TemplateSource.Directory(templateDir)
    }

    /** A kit whose own name is a reserved kit-ref target is refused in any case, before anything is written. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["cassandra", "OpenSearch"])
    fun reservedSourceKitNameWritesNothing(name: String) {
        val cl = factory.build(KitConfig(name = name, type = null), source)
        val cmd = cl.commandSpec.userObject() as KitInstallCommand

        assertThatThrownBy { cmd.execute() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("Invalid kit name '$name': reserved")
        assertThat(workingDir.list().orEmpty().filter { it.equals(name, ignoreCase = true) }).isEmpty()
    }

    /**
     * The instance name names K8s objects and a Helm release, so a kit name or a composed
     * `<kit>-<target>` that is not a DNS-1123 label of at most 53 characters is refused before
     * anything is written, even when each part passes on its own.
     */
    @ParameterizedTest(name = "[{0}] {1}")
    @CsvSource(
        "Bench, ''",
        "my_bench, ''",
        "bench, a23456789012345678901234567890123456789012345678",
    )
    fun instanceNameThatIsNotADnsLabelWritesNothing(
        kitName: String,
        target: String,
    ) {
        val config =
            KitConfig(
                name = kitName,
                type = null,
                args = listOf(KitArgSpec(flag = "--target", variable = "TARGET", type = KitArgSpec.ArgType.KIT_REF, default = "")),
            )
        val cmd = factory.build(config, source).commandSpec.userObject() as KitInstallCommand
        cmd.argValues["TARGET"] = target

        assertThatThrownBy { cmd.execute() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("Invalid kit name '${listOf(kitName, target).filter { it.isNotBlank() }.joinToString("-")}'")
            .hasMessageContaining("53 characters")
        assertThat(workingDir.list().orEmpty().filter { it.startsWith(kitName, ignoreCase = true) }).isEmpty()
    }

    /**
     * A refusal reads as its rule's message alone. The failure goes through the reporter that the
     * command executor uses, and the user sees one error line with no exception class before it.
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(
        delimiter = '|',
        value = [
            "cassandra | '' | Invalid kit name 'cassandra': reserved for the cluster's built-in datastore",
            "sysbench | cassandra | Reserved target 'cassandra', which serves only a 'cql' endpoint, " +
                "does not have the 'postgresql' endpoint required by sysbench",
        ],
    )
    fun refusalShowsOnlyItsMessage(
        kitName: String,
        target: String,
        expected: String,
    ) {
        val config =
            KitConfig(
                name = kitName,
                type = null,
                args =
                    listOf(
                        KitArgSpec(
                            flag = "--target",
                            variable = "TARGET",
                            type = KitArgSpec.ArgType.KIT_REF,
                            default = "",
                            endpoints = listOf(KitEndpoint.EndpointType.POSTGRESQL),
                        ),
                    ),
            )
        val cmd = factory.build(config, source).commandSpec.userObject() as KitInstallCommand
        cmd.argValues["TARGET"] = target

        val thrown = catchThrowable { cmd.execute() }
        CommandFailureReporter(get<EventBus>(), emptyList()).report(thrown)

        val output = get<OutputHandler>() as BufferedOutputHandler
        assertThat(output.errors.map { it.first }).containsExactly(expected)
        assertThat(output.messages).isEmpty()
    }
}
