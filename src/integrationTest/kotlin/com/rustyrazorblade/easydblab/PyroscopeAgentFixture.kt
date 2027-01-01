package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.common.Constants
import org.assertj.core.api.Assertions.assertThat
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.Network
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.Transferable
import org.testcontainers.utility.MountableFile
import java.io.File
import java.time.Duration

/**
 * One JVM that runs the pinned Pyroscope Java agent against a test server, shared by the
 * integration tests that need a real agent (`PyroscopeAgentReplayIntegrationTest`,
 * `PyroscopeProfileQueryServiceIntegrationTest`). It exists so the agent jar, the image and the
 * start-up wait are defined once, and a test brings only its agent flags and its workload.
 */
object PyroscopeAgentFixture {
    private const val JDK_IMAGE = "eclipse-temurin:21-jdk"
    private const val APP_DIR = "/app"
    private const val AGENT_STARTED = ".*Profiling started.*"

    /**
     * The pinned agent jar (`io.pyroscope:agent`, the same jar as the release the AMI and EMR
     * install), which Gradle resolves from Maven Central into its cache and passes as a system
     * property. Its version must be the one the cluster installs.
     */
    fun agentJar(): File {
        assertThat(System.getProperty("easydblab.test.pyroscopeAgentVersion"))
            .describedAs("the agent version in libs.versions.toml")
            .isEqualTo(Constants.PyroscopeJavaAgent.VERSION)
        val jar = File(checkNotNull(System.getProperty("easydblab.test.pyroscopeAgentJar")) { "run through Gradle" })
        check(jar.isFile) { "no agent jar at $jar" }
        return jar
    }

    /**
     * Starts a JDK container on [network] that runs the Java source [source] (a single file named
     * [sourceName]) with the JVM options [flags], and returns it once the agent logs that profiling
     * started. The agent jar is copied to [agentPath], where [flags]' `-javaagent:` option names it.
     * The caller owns the container and stops it.
     */
    fun startJvm(
        network: Network,
        agentPath: String,
        sourceName: String,
        source: String,
        flags: List<String>,
        startupTimeout: Duration,
    ): GenericContainer<*> {
        val command = listOf("java") + flags + "$APP_DIR/$sourceName"
        return GenericContainer(JDK_IMAGE)
            .withNetwork(network)
            .withCopyToContainer(MountableFile.forHostPath(agentJar().toPath()), agentPath)
            .withCopyToContainer(Transferable.of(source), "$APP_DIR/$sourceName")
            .withCommand(*command.toTypedArray())
            .waitingFor(Wait.forLogMessage(AGENT_STARTED, 1).withStartupTimeout(startupTimeout))
            .also { it.start() }
    }
}
