package com.rustyrazorblade.easydblab.configuration.pyroscope

import com.rustyrazorblade.easydblab.kernel.retry.pollUntilOrThrow
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.Transferable
import org.testcontainers.utility.DockerImageName
import org.testcontainers.utility.MountableFile
import java.time.Duration

/**
 * Runs the packaged naming module, `process-names.alloy`, in the Alloy release the agent runs, and
 * reads what it exports through Alloy's component API.
 *
 * One container holds two instances of the module. `static` is fed one target per row of [cases],
 * each tagged with a `case` label, so each row checks one rule on the target shapes
 * `discovery.process` emits after its join: a pod target carries `<namespace>/<container>` as
 * `service_name` and its pod meta labels, a host process carries none. `discovered` is fed by a real
 * `discovery.process` in the same container, which sees the `alloy` process and a fake JVM: a copy
 * of `/bin/sh` at `/tmp/jvm/java` that names the Cassandra main class in its arguments.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AlloyProcessNamesIntegrationTest {
    private companion object {
        const val API_PORT = 12345
        const val CONFIG_DIR = PyroscopeManifestBuilder.ALLOY_CONFIG_DIR
        const val TEST_CONFIG = "names-test.alloy"
        const val STATIC = "process_names.edl_process_names.static"
        const val DISCOVERED = "process_names.edl_process_names.discovered"
        const val CASE = "case"
        const val CASSANDRA_DAEMON = "org.apache.cassandra.service.CassandraDaemon"
        const val CASSANDRA_COMMANDLINE = "/usr/bin/java -Xmx8G -cp /usr/share/cassandra/lib/* $CASSANDRA_DAEMON"
        const val POD_LABEL = "__meta_kubernetes_pod_label_easydblab_profile_service"
        const val FAKE_JVM = "/tmp/jvm/java"
        val DISCOVERY_WAIT: Duration = Duration.ofSeconds(60)
        val DISCOVERY_POLL: Duration = Duration.ofSeconds(1)

        /** A host process: no `service_name`, as `discovery.process` emits one no pod claimed. */
        fun host(
            exe: String,
            commandline: String = exe,
        ) = mapOf("__meta_process_exe" to exe, "__meta_process_commandline" to commandline)

        /** A pod's process: `<namespace>/<container>` as `service_name`, plus [extra] pod labels. */
        fun pod(
            serviceName: String,
            exe: String,
            extra: Map<String, String> = emptyMap(),
        ) = mapOf("service_name" to serviceName, "__meta_process_exe" to exe, "__meta_process_commandline" to exe) + extra

        /** Each row: the case id, the target fed to the module, and the service_name it must leave. */
        val CASES: List<Triple<String, Map<String, String>, String>> =
            listOf(
                Triple(
                    "labelled-pod",
                    pod("default/presto-worker", "/usr/lib/jvm/bin/java", mapOf(POD_LABEL to "presto")),
                    "presto",
                ),
                Triple("unlabelled-pod", pod("tidb-cluster/tikv", "/tikv-server"), "tidb-cluster/tikv"),
                Triple("pod-named-java", pod("default/sidecar", "/usr/bin/java"), "default/sidecar"),
                // discovery.process also emits a pod target no process matched, with no exe.
                Triple("pod-without-process", mapOf("service_name" to "default/pending"), "default/pending"),
                Triple("host-cassandra", host("/usr/bin/java", CASSANDRA_COMMANDLINE), "cassandra"),
                Triple("host-pgrep-names-class", host("/usr/bin/pgrep", "pgrep -f $CASSANDRA_DAEMON"), "pgrep"),
                Triple("host-clickhouse", host("/usr/bin/clickhouse-server"), "clickhouse-server"),
                Triple("host-java-other-class", host("/usr/bin/java", "/usr/bin/java -jar app.jar"), "java"),
                // The kernel appends " (deleted)" to the exe link of a process whose binary was replaced
                // after it started, as a package upgrade does.
                Triple("host-cassandra-deleted-exe", host("/usr/bin/java (deleted)", CASSANDRA_COMMANDLINE), "cassandra"),
                Triple("host-deleted-exe", host("/usr/bin/clickhouse-server (deleted)"), "clickhouse-server"),
            )

        val TEST_ALLOY =
            """
            import.file "process_names" {
              filename = "$CONFIG_DIR/${PyroscopeManifestBuilder.PROCESS_NAMES_FILE}"
            }

            process_names.edl_process_names "static" {
              targets = [
                ${CASES.joinToString(",\n    ") { (id, labels, _) -> alloyTarget(labels + (CASE to id)) }},
              ]
            }

            discovery.process "local" {
              refresh_interval = "1s"
            }

            process_names.edl_process_names "discovered" {
              targets = discovery.process.local.targets
            }
            """.trimIndent()
    }

    private val alloy: GenericContainer<*> =
        GenericContainer(DockerImageName.parse(PyroscopeManifestBuilder.ALLOY_IMAGE))
            .withCopyToContainer(
                MountableFile.forClasspathResource(
                    "com/rustyrazorblade/easydblab/configuration/pyroscope/${PyroscopeManifestBuilder.PROCESS_NAMES_FILE}",
                ),
                "$CONFIG_DIR/${PyroscopeManifestBuilder.PROCESS_NAMES_FILE}",
            ).withCopyToContainer(Transferable.of(TEST_ALLOY), "$CONFIG_DIR/$TEST_CONFIG")
            .withCommand("run", "--server.http.listen-addr=0.0.0.0:$API_PORT", "$CONFIG_DIR/$TEST_CONFIG")
            .withExposedPorts(API_PORT)
            .waitingFor(Wait.forHttp("/-/ready").forPort(API_PORT).forStatusCode(200))

    private lateinit var api: AlloyComponentApi

    @BeforeAll
    fun start() {
        alloy.start()
        api = AlloyComponentApi("http://${alloy.host}:${alloy.getMappedPort(API_PORT)}")
    }

    @AfterAll
    fun stop() {
        alloy.stop()
    }

    fun cases(): List<Arguments> = CASES.map { (id, _, expected) -> Arguments.of(id, expected) }

    private fun staticOutput(): Map<String, Map<String, String>> = api.exportedTargets(STATIC).associateBy { it.getValue(CASE) }

    @ParameterizedTest(name = "{0} is named {1}")
    @MethodSource("cases")
    fun `the module names each static target by its rule`(
        case: String,
        expected: String,
    ) {
        assertThat(staticOutput().getValue(case)).containsEntry("service_name", expected)
    }

    @Test
    fun `every target leaves the module with profiler ebpf and none is dropped`() {
        val output = api.exportedTargets(STATIC)

        assertThat(output.map { it.getValue(CASE) }).containsExactlyInAnyOrderElementsOf(CASES.map { it.first })
        assertThat(output).allSatisfy { assertThat(it).containsEntry("profiler", "ebpf") }
    }

    @Test
    fun `real discovery names alloy by its executable and the fake JVM as cassandra`() {
        alloy.execInContainer("mkdir", "-p", "/tmp/jvm")
        alloy.execInContainer("cp", "/bin/sh", FAKE_JVM)
        // The shell stays the process: `wait` is a builtin, so the shell does not exec the last
        // command of -c. The class name is $0, so it is in the command line Alloy reads.
        val pid =
            alloy
                .execInContainer(
                    "sh",
                    "-c",
                    "$FAKE_JVM -c 'sleep 600 & wait' $CASSANDRA_DAEMON </dev/null >/dev/null 2>&1 & echo \$!",
                ).stdout
                .trim()
        // The background shell can still be the outer sh for a moment before it execs the fake JVM.
        val exe =
            pollUntilOrThrow(
                what = "/proc/$pid/exe to be $FAKE_JVM",
                timeout = DISCOVERY_WAIT,
                interval = DISCOVERY_POLL,
                done = { link: String -> link == FAKE_JVM },
            ) { alloy.execInContainer("readlink", "/proc/$pid/exe").stdout.trim() }
        assertThat(exe).isEqualTo(FAKE_JVM)

        val discovered =
            pollUntilOrThrow(
                what = "the fake JVM (pid $pid) in the discovered module's output",
                timeout = DISCOVERY_WAIT,
                interval = DISCOVERY_POLL,
                done = { targets: List<Map<String, String>> -> targets.any { it["__process_pid__"] == pid } },
            ) { api.exportedTargets(DISCOVERED) }

        assertThat(discovered.single { it["__process_pid__"] == pid })
            .containsEntry("__meta_process_exe", FAKE_JVM)
            .containsEntry("service_name", "cassandra")
            .containsEntry("profiler", "ebpf")
        // The image's /bin is a link to /usr/bin, so the kernel reports /usr/bin/alloy.
        assertThat(discovered.filter { it["__meta_process_exe"] == "/usr/bin/alloy" })
            .isNotEmpty
            .allSatisfy { assertThat(it).containsEntry("service_name", "alloy") }
    }
}
