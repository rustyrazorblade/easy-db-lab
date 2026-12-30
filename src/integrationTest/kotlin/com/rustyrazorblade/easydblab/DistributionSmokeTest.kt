package com.rustyrazorblade.easydblab

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit

/**
 * The packaged distribution, the archive a Homebrew user installs, unpacked outside the checkout and
 * run with its own start script. The AWS adapters live in the `:target-aws` module, on the AWS
 * library in `:aws-common`, and the AWS EKS target in `:target-aws-eks`, which root depends on only at
 * runtime. Each jar must ship in `lib/` and be on the start script's classpath:
 * a distribution without one still compiles and passes every in-process test, and fails only when a
 * user runs it.
 *
 * `profile show` on an AWS profile is the run: it starts the CLI's Koin graph, which binds the AWS
 * modules (among them `:aws-common`'s error handler), and decodes an AWS destination, whose classes
 * are in those jars (its credentials are `:aws-common`'s). The decode reads the serializers that
 * `TargetPlugins.load()` finds through the `META-INF/services` file in the `:target-aws` jar, so a
 * jar without that file fails the run too.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DistributionSmokeTest {
    private lateinit var install: File

    @BeforeAll
    fun unpack(
        @TempDir unpacked: File,
    ) {
        val archive = File(requireNotNull(System.getProperty(DIST_TAR_PROPERTY)) { "$DIST_TAR_PROPERTY is not set by the test task" })
        val tar = ProcessBuilder("tar", "-xzf", archive.absolutePath, "-C", unpacked.absolutePath).redirectErrorStream(true).start()
        val tarOutput = tar.inputStream.bufferedReader().readText()
        check(tar.waitFor() == 0) { "tar failed: $tarOutput" }
        install = unpacked.listFiles().orEmpty().single { it.isDirectory }
    }

    private fun lib(): List<String> = File(install, "lib").list().orEmpty().sorted()

    @Test
    fun `the AWS target and AWS library jars ship in lib beside the root and neutral jars`() {
        assertThat(lib()).anyMatch { it.matches(jarOf("target-aws")) }
        assertThat(lib()).anyMatch { it.matches(jarOf("target-aws-eks")) }
        assertThat(lib()).anyMatch { it.matches(jarOf("aws-common")) }
        assertThat(lib()).anyMatch { it.matches(jarOf("target-api")) }
        assertThat(lib()).anyMatch { it.matches(jarOf("easy-db-lab")) }
    }

    @Test
    fun `the start script puts the AWS target and AWS library jars on the classpath`() {
        val classpathLines = File(install, "bin/easy-db-lab").readLines().filter { it.startsWith("CLASSPATH=") }
        assertThat(classpathLines).describedAs("CLASSPATH= lines in the start script").hasSize(1)
        val classpath =
            classpathLines
                .single()
                .removePrefix("CLASSPATH=")
                .split(':')
                .map { it.removePrefix("\$APP_HOME/lib/") }
        listOf("target-aws", "target-aws-eks", "aws-common").forEach { module ->
            val shipped = lib().filter { it.matches(jarOf(module)) }

            assertThat(shipped).describedAs("%s jars in lib", module).hasSize(1)
            assertThat(classpath).contains(shipped.single())
        }
    }

    @Test
    fun `profile show reports an AWS profile from the unpacked distribution`(
        @TempDir home: File,
    ) {
        val userDir = File(home, "user-dir")
        val profileFile = File(userDir, "profiles/default/profile.yaml")
        profileFile.parentFile.mkdirs()
        profileFile.writeBytes(requireNotNull(javaClass.getResource(PROFILE_FIXTURE)) { "missing $PROFILE_FIXTURE" }.readBytes())
        Files.setPosixFilePermissions(profileFile.toPath(), PosixFilePermissions.fromString("rw-------"))
        val workspace = File(home, "workspace").also { it.mkdirs() }
        val output = File(home, "profile-show.out")

        val process =
            ProcessBuilder("sh", File(install, "bin/easy-db-lab").absolutePath, "profile", "show")
                .directory(workspace)
                .redirectErrorStream(true)
                .redirectOutput(output)
                .also { pb ->
                    val environment = pb.environment()
                    environment.keys.removeIf { key -> INHERITED_PREFIXES.any { key.startsWith(it) } || key in INHERITED_NAMES }
                    environment["JAVA_HOME"] = System.getProperty("java.home")
                    environment["HOME"] = home.absolutePath
                    environment["EASY_DB_LAB_USER_DIR"] = userDir.absolutePath
                }.start()
        val finished = process.waitFor(RUN_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        if (!finished) process.destroyForcibly()
        val report = output.readText()

        assertThat(finished).describedAs("profile show finished: %s", report).isTrue()
        assertThat(process.exitValue()).describedAs("profile show exit status: %s", report).isZero()
        assertThat(report)
            .contains("destination    AWS")
            .contains("keyName        easy-db-lab-smoke-key")
            .contains("accountBucket  easy-db-lab-smoke-bucket")
            .contains("credentials    aws-profile distribution-smoke")
    }

    private fun jarOf(module: String): Regex = Regex("${Regex.escape(module)}-[0-9][\\w.-]*\\.jar")

    private companion object {
        const val DIST_TAR_PROPERTY = "easydblab.test.distTar"
        const val PROFILE_FIXTURE = "/com/rustyrazorblade/easydblab/distribution/profile.yaml"
        const val RUN_TIMEOUT_SECONDS = 120L

        /** The developer's own settings that could change what the run reads: the tool's, OTel's and AWS's. */
        val INHERITED_PREFIXES = listOf("EASY_DB_LAB_", "OTEL_", "AWS_")

        /** The JVM options a start script honours (its own `EASY_DB_LAB_OPTS` is a prefix match), and the kubeconfig. */
        val INHERITED_NAMES = setOf("JAVA_OPTS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "KUBECONFIG")
    }
}
