package com.rustyrazorblade.easydblab.architecture

import com.rustyrazorblade.easydblab.commands.profiling.fixtures.ProfilingReadUsesCassandraProfiling
import com.rustyrazorblade.easydblab.services.profilereads.fixtures.ProfilingReadHoldsContext
import com.rustyrazorblade.easydblab.services.profilereads.fixtures.ProfilingReadReadsFileThroughKotlinIo
import com.rustyrazorblade.easydblab.services.profilereads.fixtures.ProfilingReadRunsRuntimeExec
import com.rustyrazorblade.easydblab.services.profilereads.fixtures.ProfilingReadStartsProcess
import com.rustyrazorblade.easydblab.services.profilereads.fixtures.ProfilingReadUsesTracingSearch
import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.base.DescribedPredicate.describe
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.ArchRule
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/**
 * The owner's rule for the `profiling` read commands (design S10 of `profiling-services`): they read
 * profile data only through `ProfileQueryService`, from Pyroscope's query API, and never from the
 * nodes (no SSH, no async-profiler control, no process, no file, no object store).
 *
 * Two rules over the classes in `commands.profiling..` and `services.profilereads..`, both on
 * direct dependencies read from bytecode: an allowlist, so a new helper fails until it is reviewed
 * and named here, and a denylist of the node access types, so the message says what was reached.
 * Each node access control fixture breaks both; each unreviewed-helper control (a tracing class,
 * the workspace `Context`) breaks only the allowlist.
 */
class ProfilingReadBoundaryTest {
    private val selected = arrayOf("$ROOT.commands.profiling..", "$ROOT.services.profilereads..")

    // As in PackageBoundaryTest: the modules' test fixtures are test code too.
    private val noTestFixtures = ImportOption { !it.contains("-test-fixtures") && !it.contains("/testFixtures/") }

    private val mainClasses: JavaClasses =
        ClassFileImporter()
            .withImportOption(ImportOption.DoNotIncludeTests())
            .withImportOption(noTestFixtures)
            .importPackages(ROOT)

    @Test
    fun `the scanned set holds the command and the adapter and no fixture`() {
        val names = mainClasses.map { it.name }

        assertThat(names).contains(
            "$ROOT.commands.profiling.ProfilingServices",
            "$ROOT.services.profilereads.pyroscope.PyroscopeProfileQueryService",
        )
        assertThat(names).doesNotContain(ProfilingReadUsesCassandraProfiling::class.java.name)
    }

    @Test
    fun `profiling reads depend only on the allowed types`() {
        allowlistRule().check(mainClasses)
    }

    @Test
    fun `profiling reads reach no node access type`() {
        denylistRule().check(mainClasses)
    }

    @ParameterizedTest
    @MethodSource("controls")
    fun `each control breaks both rules, naming itself and the forbidden type`(
        fixture: Class<*>,
        forbidden: String,
    ) {
        val violating = ClassFileImporter().importClasses(fixture)

        listOf(allowlistRule(), denylistRule()).forEach { rule ->
            assertThatThrownBy { rule.check(violating) }
                .isInstanceOf(AssertionError::class.java)
                .hasMessageContaining(fixture.name)
                .hasMessageContaining(forbidden)
        }
    }

    @ParameterizedTest
    @MethodSource("allowlistOnlyControls")
    fun `each unreviewed helper control breaks only the allowlist, naming itself and the type`(
        fixture: Class<*>,
        unreviewed: String,
    ) {
        val violating = ClassFileImporter().importClasses(fixture)

        assertThatThrownBy { allowlistRule().check(violating) }
            .isInstanceOf(AssertionError::class.java)
            .hasMessageContaining(fixture.name)
            .hasMessageContaining(unreviewed)
        denylistRule().check(violating)
    }

    private fun allowlistRule(): ArchRule =
        classes()
            .that()
            .resideInAnyPackage(*selected)
            .should()
            .onlyDependOnClassesThat(allowed)

    private fun denylistRule(): ArchRule =
        noClasses()
            .that()
            .resideInAnyPackage(*selected)
            .should()
            .dependOnClassesThat(denied)

    private companion object {
        const val ROOT = "com.rustyrazorblade.easydblab"

        /** Project packages a profiling read may use whole. */
        val ALLOWED_PROJECT_PACKAGES =
            listOf(
                "$ROOT.commands.profiling",
                "$ROOT.services.profilereads",
                "$ROOT.commands.readout",
                "$ROOT.services.trees",
                "$ROOT.annotations",
                "$ROOT.kernel",
                "$ROOT.events",
            )

        /** Project types a profiling read may use, with their nested classes. */
        val ALLOWED_PROJECT_TYPES =
            listOf(
                "$ROOT.commands.PicoBaseCommand",
                "$ROOT.commands.TimeWindowOptions",
                "$ROOT.services.ProfileQueryService",
                "$ROOT.services.ProfileSeries",
                "$ROOT.services.Profiler",
                "$ROOT.services.ProfileKind",
                "$ROOT.services.ProfileUnit",
                "$ROOT.services.ProfileCriteria",
                "$ROOT.services.BackendReadException",
                "$ROOT.services.ObservabilityHttp",
                "$ROOT.services.ObservabilityResponse",
                "$ROOT.services.BackendCall",
                "$ROOT.services.PromMatcher",
                "$ROOT.services.PromSelector",
                "$ROOT.services.PromQl",
                "$ROOT.configuration.ClusterState",
                "$ROOT.configuration.ClusterStateManager",
                // From common, only what the read code uses: Context, the link-safe delete, the
                // atomic writes and PackagedExecutable reach the local disk.
                "$ROOT.common.Constants",
                "$ROOT.common.TimeWindow",
                "$ROOT.common.TimeTextKt",
            )

        /** Libraries a profiling read may use whole. */
        val ALLOWED_LIBRARY_PACKAGES =
            listOf(
                "kotlin",
                "kotlinx.serialization",
                "picocli",
                "org.koin",
                "io.github.oshai",
                // The nullability annotations the Kotlin compiler writes on every signature.
                "org.jetbrains.annotations",
                "java.util",
                "java.time",
                "java.math",
            )

        /** The JDK packages a profiling read may use, but not their subpackages. */
        val ALLOWED_JDK_PACKAGES = listOf("java.lang", "java.lang.invoke", "java.lang.annotation")

        /**
         * The Kotlin file helpers (`File.readText()` compiles to `kotlin.io.FilesKt`, the `Path`
         * helpers to `kotlin.io.path`), refused although `kotlin` is allowed. `kotlin.io.ConsoleKt`
         * stays allowed for `println`.
         */
        const val KOTLIN_FILES_FACADE = "kotlin.io.FilesKt"
        val KOTLIN_FILE_PACKAGES = listOf("kotlin.io.path")

        /** [name] is a part of the `kotlin.io.FilesKt` facade, or the facade itself. */
        fun isKotlinFileHelper(
            name: String,
            packageName: String,
        ): Boolean = name.startsWith(KOTLIN_FILES_FACADE) || inPackage(packageName, KOTLIN_FILE_PACKAGES)

        /** The process types `java.lang` holds; a read never starts or inspects a process. */
        val PROCESS_TYPES = listOf("java.lang.Runtime", "java.lang.Process", "java.lang.ProcessBuilder", "java.lang.ProcessHandle")

        /**
         * The `java.io` types a read needs: the exceptions `BackendCall` classifies, and
         * `PrintStream`, which Kotlin's inline `print` and `println` compile to.
         */
        val ALLOWED_JAVA_IO =
            listOf("java.io.IOException", "java.io.InterruptedIOException", "java.io.UncheckedIOException", "java.io.PrintStream")

        /** Node access types, named one by one so the denylist message says what was reached. */
        val DENIED_TYPES =
            listOf(
                "$ROOT.services.CassandraProfilingService",
                "$ROOT.providers.ssh.RemoteOperationsService",
                "$ROOT.providers.ssh.SshRoute",
                "$ROOT.services.ClusterTooling",
                "$ROOT.services.K8sPodOperations",
                "$ROOT.services.K8sService",
                "$ROOT.services.K8sClientProvider",
                "$ROOT.kubernetes.KubernetesClientFactory",
                "$ROOT.providers.docker.ContainerExecutor",
                "$ROOT.services.ObjectStore",
                "java.lang.ProcessBuilder",
                "java.lang.Runtime",
                "java.lang.Process",
                "java.lang.ProcessHandle",
                "java.io.File",
                "java.io.FileInputStream",
                "java.io.FileOutputStream",
                "java.io.FileReader",
                "java.io.FileWriter",
                "java.io.RandomAccessFile",
                "java.net.Socket",
            )

        /** Node access packages, with their subpackages. */
        val DENIED_PACKAGES =
            listOf(
                "$ROOT.commands.cassandra.profiler",
                "$ROOT.providers.ssh",
                "io.fabric8",
                "okhttp3",
                "java.nio.file",
                "java.nio.channels",
                "java.net.http",
            )

        fun isType(
            name: String,
            types: List<String>,
        ): Boolean = types.any { name == it || name.startsWith("$it$") }

        fun inPackage(
            packageName: String,
            packages: List<String>,
        ): Boolean = packages.any { packageName == it || packageName.startsWith("$it.") }

        /** An array is judged by its element type, and a primitive is always allowed. */
        fun JavaClass.element(): JavaClass = if (isArray) baseComponentType else this

        val allowed: DescribedPredicate<JavaClass> =
            describe("an allowed type (design S10 of profiling-services)") { target ->
                val type = target.element()
                val name = type.name
                val pkg = type.packageName
                when {
                    type.isPrimitive -> true
                    isType(name, PROCESS_TYPES) -> false
                    isKotlinFileHelper(name, pkg) -> false
                    inPackage(pkg, ALLOWED_PROJECT_PACKAGES) -> true
                    isType(name, ALLOWED_PROJECT_TYPES) -> true
                    inPackage(pkg, ALLOWED_LIBRARY_PACKAGES) -> true
                    pkg in ALLOWED_JDK_PACKAGES -> true
                    else -> isType(name, ALLOWED_JAVA_IO)
                }
            }

        val denied: DescribedPredicate<JavaClass> =
            describe("a node access type (design S10 of profiling-services)") { target ->
                val type = target.element()
                isType(type.name, DENIED_TYPES) ||
                    inPackage(type.packageName, DENIED_PACKAGES) ||
                    isKotlinFileHelper(type.name, type.packageName)
            }

        @JvmStatic
        fun controls(): List<Arguments> =
            listOf(
                Arguments.of(ProfilingReadUsesCassandraProfiling::class.java, "$ROOT.services.CassandraProfilingService"),
                Arguments.of(ProfilingReadStartsProcess::class.java, "java.lang.ProcessBuilder"),
                Arguments.of(ProfilingReadRunsRuntimeExec::class.java, "java.lang.Runtime"),
                Arguments.of(ProfilingReadReadsFileThroughKotlinIo::class.java, "kotlin.io.FilesKt"),
            )

        @JvmStatic
        fun allowlistOnlyControls(): List<Arguments> =
            listOf(
                Arguments.of(ProfilingReadUsesTracingSearch::class.java, "$ROOT.services.tracing.DurationSortSearch"),
                Arguments.of(ProfilingReadHoldsContext::class.java, "$ROOT.common.Context"),
            )
    }
}
