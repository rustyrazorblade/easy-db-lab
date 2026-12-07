package com.rustyrazorblade.easydblab.architecture

import com.rustyrazorblade.easydblab.CycleRootFixture
import com.rustyrazorblade.easydblab.architecture.fixtures.AwsRetryOutsideAdapter
import com.rustyrazorblade.easydblab.architecture.fixtures.LeaseS3OutsideAdapter
import com.rustyrazorblade.easydblab.architecture.fixtures.SdkOnlyInCatch
import com.rustyrazorblade.easydblab.architecture.fixtures.SdkTypeInField
import com.rustyrazorblade.easydblab.commands.fixtures.CommandsReadAwsInitField
import com.rustyrazorblade.easydblab.commands.fixtures.CommandsUseDi
import com.rustyrazorblade.easydblab.commands.fixtures.CommandsUseRootPackage
import com.rustyrazorblade.easydblab.common.fixtures.CommonUsesUpperLayers
import com.rustyrazorblade.easydblab.configuration.fixtures.ConfigurationUsesCommands
import com.rustyrazorblade.easydblab.configuration.fixtures.ConfigurationUsesServices
import com.rustyrazorblade.easydblab.containers.fixtures.ContainersUseUpperLayers
import com.rustyrazorblade.easydblab.cyclealpha.CycleAlphaFixture
import com.rustyrazorblade.easydblab.cyclebeta.CycleBetaFixture
import com.rustyrazorblade.easydblab.cyclerootpeer.CycleRootPeerFixture
import com.rustyrazorblade.easydblab.events.fixtures.EventsUseAdapter
import com.rustyrazorblade.easydblab.kernel.fixtures.KernelUsesUpperLayers
import com.rustyrazorblade.easydblab.profiling.fixtures.ProfilingUsesConfiguration
import com.rustyrazorblade.easydblab.providers.ssh.fixtures.SshUsesAwsAndTransport
import com.rustyrazorblade.easydblab.proxy.fixtures.ProxyUsesServices
import com.rustyrazorblade.easydblab.services.bringup.BringUpUsesRootServices
import com.rustyrazorblade.easydblab.services.bringup.aws.fixtures.BringUpAwsUsesDi
import com.rustyrazorblade.easydblab.services.bringup.aws.fixtures.BringUpAwsUsesK3s
import com.rustyrazorblade.easydblab.services.fixtures.ServicesUseDi
import com.rustyrazorblade.easydblab.services.fixtures.ServicesUseServer
import com.tngtech.archunit.base.DescribedPredicate.describe
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage
import com.tngtech.archunit.core.domain.JavaClass.Predicates.resideOutsideOfPackages
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.domain.JavaCodeUnit
import com.tngtech.archunit.core.domain.JavaMethodCall
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.ArchCondition
import com.tngtech.archunit.lang.ConditionEvents
import com.tngtech.archunit.lang.SimpleConditionEvent
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.codeUnits
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.library.dependencies.SliceAssignment
import com.tngtech.archunit.library.dependencies.SliceIdentifier
import com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Where cloud SDK types may appear, and which package dependencies stay broken.
 *
 * The AWS SDK belongs to the AWS adapter packages (`providers.aws..` and `services.aws..` in the CLI,
 * `compactorlease.aws..` in the lease agent module); anything else that names an SDK type blocks a
 * second cloud. These rules scan main classes only, carry no allowlist, and read compiled bytecode, so
 * they also see types no import shows (an inferred return type, a reified binding, a class literal).
 * The lease agent module shares the package root and is on the classpath, so the same scan covers it.
 */
class PackageBoundaryTest {
    private val root = "com.rustyrazorblade.easydblab"
    private val sdk = "software.amazon.awssdk.."
    private val adapters = arrayOf("$root.providers.aws..", "$root.services.aws..", "$root.compactorlease.aws..")

    // DoNotIncludeTests knows only the test output directories. The modules' test fixtures reach
    // this classpath as `*-test-fixtures.jar` (or a `testFixtures` classes directory) and are test
    // code too, so they are left out the same way.
    private val noTestFixtures = ImportOption { !it.contains("-test-fixtures") && !it.contains("/testFixtures/") }

    private val mainClasses: JavaClasses =
        ClassFileImporter()
            .withImportOption(ImportOption.DoNotIncludeTests())
            .withImportOption(noTestFixtures)
            .importPackages(root)

    @Test
    fun `the scanned set holds both entry points and no test support`() {
        val names = mainClasses.map { it.name }

        assertThat(names).contains(
            "$root.MainKt",
            "$root.compactorlease.LeaseAgentMainKt",
            "$root.events.EventBus",
            "$root.providers.aws.AwsClientsModuleKt",
        )
        assertThat(names).doesNotContain("$root.BaseKoinTest", "$root.NeutralKoinTest", "$root.AwsSdkStubs", "$root.SharedLocalStack")
    }

    @Test
    fun `no class outside the adapters depends on an SDK type`() {
        sdkDependencyRule().check(mainClasses)
    }

    @Test
    fun `no code outside the adapters catches an SDK throwable`() {
        sdkCatchRule().check(mainClasses)
    }

    @Test
    fun `the dependency rule fails on a class outside the adapters that holds an SDK type`() {
        val violating = ClassFileImporter().importClasses(SdkTypeInField::class.java)

        assertThatThrownBy { sdkDependencyRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining("SdkTypeInField")
    }

    @Test
    fun `the catch rule fails on a class outside the adapters that names an SDK type only in a catch`() {
        val violating = ClassFileImporter().importClasses(SdkOnlyInCatch::class.java)

        assertThatThrownBy { sdkCatchRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining("SdkOnlyInCatch")
            .hasMessageContaining("software.amazon.awssdk.core.exception.SdkException")
    }

    private fun sdkDependencyRule() =
        noClasses()
            .that()
            .resideOutsideOfPackages(*adapters)
            .should()
            .dependOnClassesThat()
            .resideInAPackage(sdk)

    private fun sdkCatchRule() =
        codeUnits()
            .that()
            .areDeclaredInClassesThat()
            .resideOutsideOfPackages(*adapters)
            .should(notCatchSdkThrowables())

    /**
     * The lease agent's S3 adapter (`compactorlease.aws`) is for the AWS adapters and the agent itself.
     * `CompactorLeaseReader` reads the lease through a function the AWS module supplies, so the
     * neutral `services` package names no S3 adapter.
     */
    @Test
    fun `no class outside the adapters and the lease agent uses the lease S3 adapter`() {
        leaseAdapterRule().check(mainClasses)
    }

    @Test
    fun `the lease adapter rule fails on a class outside the adapters that names it`() {
        val violating = ClassFileImporter().importClasses(LeaseS3OutsideAdapter::class.java)

        assertThatThrownBy { leaseAdapterRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(LeaseS3OutsideAdapter::class.java.name)
            .hasMessageContaining("$root.compactorlease.aws.S3ConditionalObjects")
    }

    private fun leaseAdapterRule() =
        noClasses()
            .that()
            .resideOutsideOfPackages(*adapters, "$root.compactorlease..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("$root.compactorlease.aws..")

    /**
     * The AWS init settings (`AwsInitConfig`: AMI, EBS, EMR, OpenSearch) are read only by the AWS
     * adapter packages and `configuration.aws`, which writes them to `state.json`. `init` builds one;
     * `up` and `spark init` ask the functions in `services/aws/AwsInitSettings`.
     */
    @Test
    fun `no class outside the AWS packages reads an AWS init field`() {
        awsInitFieldRule().check(mainClasses)
    }

    @Test
    fun `the AWS init field rule fails on a command that reads one`() {
        val violating = ClassFileImporter().importClasses(CommandsReadAwsInitField::class.java)

        assertThatThrownBy { awsInitFieldRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(CommandsReadAwsInitField::class.java.name)
            .hasMessageContaining("$root.configuration.aws.AwsInitConfig.getAmi()")
    }

    private fun awsInitFieldRule() =
        noClasses()
            .that()
            .resideOutsideOfPackages(*adapters, "$root.configuration.aws..")
            .should()
            .callMethodWhere(
                describe<JavaMethodCall>("a method of AwsInitConfig other than getKind") { call ->
                    call.targetOwner.name == "$root.configuration.aws.AwsInitConfig" && call.name != "getKind"
                },
            )

    /**
     * Code that is not AWS retries and polls through `kernel.retry`, so a second provider's adapter and
     * the neutral layers never import `providers.aws` to wait. The AWS policies (`RetryUtil`) and the
     * AWS wait (`pollUntilOrTimeout`, `isTransientAwsFailure`, in `PollUntilKt`) are adapter-only.
     * `Up` still calls the `withVpcAutoCidrRetry` wrapper until the auto-CIDR loop moves into the
     * adapter (#1244), so the wrappers file is not named here.
     */
    @Test
    fun `no class outside the adapters uses the AWS retry policies or the AWS wait`() {
        awsRetryRule().check(mainClasses)
    }

    @Test
    fun `the AWS retry rule fails on a class outside the adapters that uses them`() {
        val violating = ClassFileImporter().importClasses(AwsRetryOutsideAdapter::class.java)

        assertThatThrownBy { awsRetryRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining("$root.providers.aws.RetryUtil")
            .hasMessageContaining("$root.providers.aws.PollUntilKt")
    }

    private fun awsRetryRule() =
        noClasses()
            .that()
            .resideOutsideOfPackages(*adapters)
            .should()
            .dependOnClassesThat()
            .haveFullyQualifiedName("$root.providers.aws.RetryUtil")
            .orShould()
            .dependOnClassesThat()
            .haveFullyQualifiedName("$root.providers.aws.PollUntilKt")

    /** The kernel is the bottom layer: commands, services and providers all use it, so it uses none of them. */
    @Test
    fun `the kernel does not depend on commands, services, providers, exceptions or proxy`() {
        kernelLayerRule().check(mainClasses)
    }

    @Test
    fun `the kernel rule fails on a kernel class that uses a service, an exception and the proxy`() {
        val violating = ClassFileImporter().importClasses(KernelUsesUpperLayers::class.java)

        assertThatThrownBy { kernelLayerRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(KernelUsesUpperLayers::class.java.name)
            .hasMessageContaining("$root.services.K8sService")
            .hasMessageContaining("$root.exceptions.ConfigurationException")
            .hasMessageContaining("$root.proxy.ProxyConstants")
    }

    private fun kernelLayerRule() =
        noClasses()
            .that()
            .resideInAPackage("$root.kernel..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "$root.commands..",
                "$root.services..",
                "$root.providers..",
                "$root.exceptions..",
                "$root.proxy..",
            )

    /**
     * The root package is the composition root: `Main`, `CommandLineParser`, `ParserStartup` and
     * `StartupRedisCheck`. It wires every layer, so no class outside it imports a root-package type;
     * `Context` and `ContextFactory`, which the layers share, live in `common`.
     */
    @Test
    fun `no class outside the root package uses a root-package type`() {
        rootPackageRule().check(mainClasses)
    }

    @Test
    fun `the root-package rule fails on a command that names a root-package type`() {
        val violating = ClassFileImporter().importClasses(CommandsUseRootPackage::class.java)

        assertThatThrownBy { rootPackageRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(CommandsUseRootPackage::class.java.name)
            .hasMessageContaining("$root.CommandLineParser")
    }

    private fun rootPackageRule() =
        noClasses()
            .that()
            .resideOutsideOfPackage(root)
            .should()
            .dependOnClassesThat()
            .resideInAPackage(root)

    /**
     * The top-level packages form no cycle, root package included. The `(*)..` slice pattern would
     * skip the classes that sit directly in the root package, so each class is assigned to its
     * first package segment below the root, or to `(root)`, by hand. There is no allowlist.
     */
    @Test
    fun `the top-level packages have no cycles`() {
        topLevelCycleRule().check(mainClasses)
    }

    @Test
    fun `the cycle rule fails on two top-level packages that use each other`() {
        val violating =
            ClassFileImporter().importClasses(CycleAlphaFixture::class.java, CycleBetaFixture::class.java)

        assertThatThrownBy { topLevelCycleRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining("cyclealpha")
            .hasMessageContaining("cyclebeta")
    }

    @Test
    fun `the cycle rule counts the root package as a slice of its own`() {
        val violating =
            ClassFileImporter().importClasses(CycleRootFixture::class.java, CycleRootPeerFixture::class.java)

        assertThatThrownBy { topLevelCycleRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining("(root)")
            .hasMessageContaining("cyclerootpeer")
    }

    private fun topLevelCycleRule() = slices().assignedFrom(topLevelSlices).should().beFreeOfCycles()

    private val topLevelSlices =
        object : SliceAssignment {
            override fun getDescription(): String = "top-level package of $root, the root package as (root)"

            override fun getIdentifierOf(javaClass: JavaClass): SliceIdentifier =
                when {
                    javaClass.packageName == root -> SliceIdentifier.of("(root)")
                    javaClass.packageName.startsWith("$root.") ->
                        SliceIdentifier.of(javaClass.packageName.removePrefix("$root.").substringBefore('.'))
                    else -> SliceIdentifier.ignore()
                }
        }

    /** `common` is below every layer, so it names none of them. */
    @Test
    fun `common does not depend on commands, services, providers, configuration or proxy`() {
        commonLayerRule().check(mainClasses)
    }

    @Test
    fun `the common rule fails on a common class that uses a command, state, a service and the proxy`() {
        val violating = ClassFileImporter().importClasses(CommonUsesUpperLayers::class.java)

        assertThatThrownBy { commonLayerRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(CommonUsesUpperLayers::class.java.name)
            .hasMessageContaining("$root.commands.Prompter")
            .hasMessageContaining("$root.configuration.ClusterState")
            .hasMessageContaining("$root.providers.docker.DockerException")
            .hasMessageContaining("$root.services.K8sService")
            .hasMessageContaining("$root.proxy.ProxyConstants")
    }

    private fun commonLayerRule() =
        noClasses()
            .that()
            .resideInAPackage("$root.common..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(
                "$root.commands..",
                "$root.services..",
                "$root.providers..",
                "$root.configuration..",
                "$root.proxy..",
            )

    /** The proxy sits below the services that use it, so it names none of them. `ResourceManager` lives in `kernel`. */
    @Test
    fun `proxy does not depend on services`() {
        proxyLayerRule().check(mainClasses)
    }

    @Test
    fun `the proxy rule fails on a proxy class that uses a service`() {
        val violating = ClassFileImporter().importClasses(ProxyUsesServices::class.java)

        assertThatThrownBy { proxyLayerRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(ProxyUsesServices::class.java.name)
            .hasMessageContaining("$root.services.K8sService")
    }

    private fun proxyLayerRule() =
        noClasses()
            .that()
            .resideInAPackage("$root.proxy..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("$root.services..")

    /** A command builds the configuration, so the configuration names no command. */
    @Test
    fun `configuration does not depend on commands`() {
        configurationCommandsRule().check(mainClasses)
    }

    @Test
    fun `the configuration rule fails on a configuration class that uses a command`() {
        val violating = ClassFileImporter().importClasses(ConfigurationUsesCommands::class.java)

        assertThatThrownBy { configurationCommandsRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(ConfigurationUsesCommands::class.java.name)
            .hasMessageContaining("$root.commands.Prompter")
    }

    private fun configurationCommandsRule() =
        noClasses()
            .that()
            .resideInAPackage("$root.configuration..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("$root.commands..")

    /**
     * Every listener and adapter depends on the events, so the events depend on none of them. The rule
     * names the packages `events` may use (`common` and `kernel` beside itself); a new adapter package
     * is then caught without a change here. Third-party and JDK types are outside the project root.
     */
    @Test
    fun `events depend only on events, common and kernel`() {
        eventsLayerRule().check(mainClasses)
    }

    @Test
    fun `the events rule fails on an events class that uses an adapter package`() {
        val violating = ClassFileImporter().importClasses(EventsUseAdapter::class.java)

        assertThatThrownBy { eventsLayerRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(EventsUseAdapter::class.java.name)
            .hasMessageContaining("$root.ssh.ISSHClient")
    }

    private fun eventsLayerRule() =
        noClasses()
            .that()
            .resideInAPackage("$root.events..")
            .should()
            .dependOnClassesThat(
                resideInAPackage("$root..")
                    .and(resideOutsideOfPackages("$root.events..", "$root.common..", "$root.kernel..")),
            )

    /** The services build on the manifest builders and state in `configuration`, so `configuration` names no service. */
    @Test
    fun `configuration does not depend on services`() {
        configurationServicesRule().check(mainClasses)
    }

    @Test
    fun `the configuration services rule fails on a configuration class that uses a service`() {
        val violating = ClassFileImporter().importClasses(ConfigurationUsesServices::class.java)

        assertThatThrownBy { configurationServicesRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(ConfigurationUsesServices::class.java.name)
            .hasMessageContaining("$root.services.K8sService")
    }

    private fun configurationServicesRule() =
        noClasses()
            .that()
            .resideInAPackage("$root.configuration..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("$root.services..")

    /**
     * `containers` holds the neutral build types (the image enum, the build site and builder ports) that
     * providers and services both use, so it names neither, nor a command. The Packer orchestration that
     * needs Docker, SSH and credentials is in `services.packer`. Providers may still use the `containers`
     * types (`Docker` pulls a `Containers` image, `Ec2BuilderInstances` implements `BuilderInstances`),
     * so there is no rule against `providers` -> `containers`.
     */
    @Test
    fun `containers do not depend on commands, services or providers`() {
        containersLayerRule().check(mainClasses)
    }

    @Test
    fun `the containers rule fails on a containers class that uses a command, a service and a provider`() {
        val violating = ClassFileImporter().importClasses(ContainersUseUpperLayers::class.java)

        assertThatThrownBy { containersLayerRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(ContainersUseUpperLayers::class.java.name)
            .hasMessageContaining("$root.commands.Prompter")
            .hasMessageContaining("$root.services.K8sService")
            .hasMessageContaining("$root.providers.docker.Docker")
    }

    private fun containersLayerRule() =
        noClasses()
            .that()
            .resideInAPackage("$root.containers..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("$root.commands..", "$root.services..", "$root.providers..")

    /**
     * `server` is the top-level Ktor adapter and reads the services, so `services` names none of it.
     * The `ClusterStatusCollector` Koin binding lives in `server.serverModule` for that reason.
     */
    @Test
    fun `services do not depend on server`() {
        servicesServerRule().check(mainClasses)
    }

    @Test
    fun `the services server rule fails on a services class that uses the server`() {
        val violating = ClassFileImporter().importClasses(ServicesUseServer::class.java)

        assertThatThrownBy { servicesServerRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(ServicesUseServer::class.java.name)
            .hasMessageContaining("$root.server.ClusterStatusCollector")
    }

    private fun servicesServerRule() =
        noClasses()
            .that()
            .resideInAPackage("$root.services..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("$root.server..")

    /**
     * The bring-up ports and `ClusterStateWriter` move to the neutral API module with no provider code,
     * so `services.bringup` names nothing in the `services` package itself. `mergeByAlias` lives beside
     * `ClusterStateWriter` for that reason.
     */
    @Test
    fun `bring-up does not depend on the services package`() {
        bringUpServicesRule().check(mainClasses)
    }

    @Test
    fun `the bring-up rule fails on a bring-up class that uses a services class`() {
        val violating = ClassFileImporter().importClasses(BringUpUsesRootServices::class.java)

        assertThatThrownBy { bringUpServicesRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(BringUpUsesRootServices::class.java.name)
            .hasMessageContaining("$root.services.ExternalIpService")
    }

    private fun bringUpServicesRule() =
        noClasses()
            .that()
            .resideInAPackage("$root.services.bringup")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("$root.services")

    /**
     * `di` is the wiring layer: it joins the EC2 bring-up adapters to the K3s steps (`Ec2K3sBringUp`,
     * bound in `bringUpModule`), so `services` names none of it. A `services` -> `di` edge would also
     * close a cycle with `KoinModules`.
     */
    @Test
    fun `services do not depend on di`() {
        servicesDiRule().check(mainClasses)
    }

    @Test
    fun `the services di rule fails on a services class that uses di`() {
        val violating = ClassFileImporter().importClasses(ServicesUseDi::class.java)

        assertThatThrownBy { servicesDiRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(ServicesUseDi::class.java.name)
            .hasMessageContaining("$root.di.KoinModules")
    }

    private fun servicesDiRule() =
        noClasses()
            .that()
            .resideInAPackage("$root.services..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("$root.di..")

    /** The EC2 bring-up adapters and the K3s steps name each other nowhere; `di` joins them. */
    @Test
    fun `the EC2 bring-up adapters do not depend on the K3s steps`() {
        bringUpAdaptersRule().check(mainClasses)
    }

    @Test
    fun `the bring-up adapter rule fails on an EC2 adapter class that uses the K3s steps`() {
        val violating = ClassFileImporter().importClasses(BringUpAwsUsesK3s::class.java)

        assertThatThrownBy { bringUpAdaptersRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(BringUpAwsUsesK3s::class.java.name)
            .hasMessageContaining("$root.services.bringup.k3s.K3sBringUpSteps")
    }

    @Test
    fun `the bring-up adapter rule fails on an EC2 adapter class that uses di`() {
        val violating = ClassFileImporter().importClasses(BringUpAwsUsesDi::class.java)

        assertThatThrownBy { bringUpAdaptersRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(BringUpAwsUsesDi::class.java.name)
            .hasMessageContaining("$root.di.KoinModules")
    }

    private fun bringUpAdaptersRule() =
        noClasses()
            .that()
            .resideInAPackage("$root.services.bringup.aws..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("$root.services.bringup.k3s..")
            .orShould()
            .dependOnClassesThat()
            .resideInAPackage("$root.di..")

    /** `di` wires the commands, so the commands name none of it. The picocli factory `KoinCommandFactory` lives in `commands`. */
    @Test
    fun `commands do not depend on di`() {
        commandsDiRule().check(mainClasses)
    }

    @Test
    fun `the commands rule fails on a command class that uses di`() {
        val violating = ClassFileImporter().importClasses(CommandsUseDi::class.java)

        assertThatThrownBy { commandsDiRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(CommandsUseDi::class.java.name)
            .hasMessageContaining("$root.di.KoinModules")
    }

    private fun commandsDiRule() =
        noClasses()
            .that()
            .resideInAPackage("$root.commands..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("$root.di..")

    /** The manifest builders in `configuration` use `profiling`, so `profiling` names none of `configuration`. */
    @Test
    fun `profiling does not depend on configuration`() {
        profilingLayerRule().check(mainClasses)
    }

    @Test
    fun `the profiling rule fails on a profiling class that uses configuration`() {
        val violating = ClassFileImporter().importClasses(ProfilingUsesConfiguration::class.java)

        assertThatThrownBy { profilingLayerRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(ProfilingUsesConfiguration::class.java.name)
            .hasMessageContaining("$root.configuration.ClusterState")
    }

    private fun profilingLayerRule() =
        noClasses()
            .that()
            .resideInAPackage("$root.profiling..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("$root.configuration..")

    @Test
    fun `providers do not depend on services`() {
        noClasses()
            .that()
            .resideInAPackage("$root.providers..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("$root.services..")
            .check(mainClasses)
    }

    @Test
    fun `configuration does not depend on providers`() {
        noClasses()
            .that()
            .resideInAPackage("$root.configuration..")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("$root.providers..")
            .check(mainClasses)
    }

    /**
     * The SSH layer names no transport and no AWS adapter: the destination's Koin module binds the one
     * `SshRoute` (and the regional remote operations) it chose from its own destination, so a second destination adds its own
     * module and `providers.ssh` changes nothing.
     *
     * Control: import `SsmSshRoute`, `SshTransport` or `AwsDestinationAccess` in `SSHModule`; the rule fails naming it.
     */
    @Test
    fun `the SSH layer does not depend on an AWS adapter or the SSH transport`() {
        sshLayerRule().check(mainClasses)
    }

    @Test
    fun `the SSH rule fails on an ssh class that names an AWS route and the transport`() {
        val violating = ClassFileImporter().importClasses(SshUsesAwsAndTransport::class.java)

        assertThatThrownBy { sshLayerRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(SshUsesAwsAndTransport::class.java.name)
            .hasMessageContaining("$root.providers.aws.ssm.SsmSshRoute")
            .hasMessageContaining("$root.configuration.SshTransport")
            .hasMessageContaining("$root.configuration.profile.aws.AwsDestinationAccess")
    }

    private fun sshLayerRule() =
        noClasses()
            .that()
            .resideInAPackage("$root.providers.ssh..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("$root.providers.aws..", "$root.services.aws..", "$root.configuration.profile.aws..")
            .orShould()
            .dependOnClassesThat()
            .haveFullyQualifiedName("$root.configuration.SshTransport")

    /**
     * The profile model and its store name no destination type, so a second destination adds its own
     * package beside `aws` without changing them.
     *
     * Control: import `AwsDestination` in `ProfileStore`; the rule fails naming it.
     */
    @Test
    fun `the profile core does not depend on the AWS destination`() {
        noClasses()
            .that()
            .resideInAPackage("$root.configuration.profile")
            .should()
            .dependOnClassesThat()
            .resideInAPackage("$root.configuration.profile.aws..")
            .check(mainClasses)
    }

    /**
     * The `s3://` scheme belongs to the S3 adapter: a neutral class takes a URI from
     * `ObjectStore.uriOf` and reads one with `ObjectStore.parseUri`, so a second store renders its own.
     * A string constant leaves no trace in bytecode that names its use, so this rule reads the main
     * Kotlin sources of every module. Comment and KDoc lines may still name the scheme.
     */
    @Test
    fun `no class outside the adapters renders an s3 URI`() {
        val sourcesByTree =
            MAIN_SOURCE_TREES.associateWith { tree ->
                File(tree).walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
            }
        // A tree that moved would be skipped silently, so each one must hold sources.
        assertThat(sourcesByTree.filterValues { it.isEmpty() }.keys).isEmpty()

        assertThat(s3UriLiterals(sourcesByTree.values.flatten())).isEmpty()
    }

    @Test
    fun `the s3 URI rule fails on a neutral class that renders one and passes the adapter`(
        @TempDir dir: File,
    ) {
        val pkg = File(dir, "com/rustyrazorblade/easydblab/services")
        val neutral =
            File(pkg, "Neutral.kt").also {
                it.parentFile.mkdirs()
                it.writeText(
                    listOf(
                        "/**",
                        " * Renders s3://bucket/key in KDoc only.",
                        " */",
                        "// s3:// in a comment",
                        "val uri = \"s3://\$bucket\"",
                        "val script = \"\"\"",
                        "    # s3://bucket in a YAML comment",
                        "    // s3://bucket in a script line",
                        "\"\"\"",
                        "/* s3:// */ val after = \"\"\"done\"\"\"",
                        "/* x */ val opened = \"\"\"",
                        "    // s3://bucket after a closed comment",
                        "\"\"\"",
                        "/*",
                        " s3:// in a block */ val tail = \"s3://tail\"",
                        "val trailing = path() // s3://bucket in a trailing comment",
                        "val glob = \"/*\"",
                        "val hidden = \"s3://after-glob\"",
                        "val quotes = \"\\\"\\\"\\\"\"",
                        "val after = \"s3://after-quotes\"",
                    ).joinToString("\n", postfix = "\n"),
                )
            }
        val adapter =
            File(pkg, "aws/Adapter.kt").also {
                it.parentFile.mkdirs()
                it.writeText("val uri = \"s3://\$bucket\"\n")
            }

        assertThat(s3UriLiterals(listOf(neutral, adapter)))
            .containsExactly(
                "${neutral.invariantSeparatorsPath}:5: val uri = \"s3://\$bucket\"",
                "${neutral.invariantSeparatorsPath}:7: # s3://bucket in a YAML comment",
                "${neutral.invariantSeparatorsPath}:8: // s3://bucket in a script line",
                "${neutral.invariantSeparatorsPath}:12: // s3://bucket after a closed comment",
                "${neutral.invariantSeparatorsPath}:15: val tail = \"s3://tail\"",
                "${neutral.invariantSeparatorsPath}:18: val hidden = \"s3://after-glob\"",
                "${neutral.invariantSeparatorsPath}:20: val after = \"s3://after-quotes\"",
            )
    }

    /** Each line outside the adapter packages that holds the `s3://` scheme in code, as `path:line: text`. */
    private fun s3UriLiterals(sources: List<File>): List<String> =
        sources
            .filterNot { file -> ADAPTER_DIRS.any { file.invariantSeparatorsPath.contains(it) } }
            .flatMap { file ->
                KotlinCodeScan
                    .codeLines(file.readLines())
                    .filter { (_, line) -> line.contains(S3_SCHEME) }
                    .map { (index, line) -> "${file.invariantSeparatorsPath}:${index + 1}: ${line.trim()}" }
            }

    /**
     * ArchUnit's dependency rule misses an SDK type that appears only in a `catch` clause, so this
     * reads each code unit's try-catch blocks. The message names the method, the SDK type and where.
     */
    private fun notCatchSdkThrowables(): ArchCondition<JavaCodeUnit> =
        object : ArchCondition<JavaCodeUnit>("not catch a software.amazon.awssdk throwable") {
            override fun check(
                unit: JavaCodeUnit,
                events: ConditionEvents,
            ) {
                unit.tryCatchBlocks
                    .flatMap { it.caughtThrowables }
                    .filter { isSdk(it) }
                    .forEach { caught ->
                        events.add(
                            SimpleConditionEvent.violated(
                                unit,
                                "${unit.fullName} catches ${caught.name} (${unit.sourceCodeLocation})",
                            ),
                        )
                    }
            }

            private fun isSdk(type: JavaClass): Boolean = type.packageName.startsWith("software.amazon.awssdk")
        }

    private companion object {
        const val S3_SCHEME = "s3://"
        val MAIN_SOURCE_TREES =
            listOf(
                "src/main/kotlin",
                "compactor-lease/src/main/kotlin",
                "target-api/src/main/kotlin",
                "target-aws/src/main/kotlin",
            )
        val ADAPTER_DIRS =
            listOf("/easydblab/providers/aws/", "/easydblab/services/aws/", "/easydblab/compactorlease/aws/")
    }
}
