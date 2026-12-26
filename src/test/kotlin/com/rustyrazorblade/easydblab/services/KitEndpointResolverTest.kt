package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.exceptions.ConfigurationException
import com.rustyrazorblade.easydblab.kubernetes.KubernetesPod
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import java.time.Duration

/**
 * Tests for DefaultKitEndpointResolver — resolves target kit endpoints into TARGET_* env vars.
 */
class KitEndpointResolverTest {
    @TempDir
    lateinit var workspaceDir: File

    private lateinit var resolver: KitEndpointResolver

    private val dbHost =
        ClusterHost(
            publicIp = "1.2.3.4",
            privateIp = "10.0.1.5",
            alias = "db0",
            availabilityZone = "us-west-2a",
            instanceId = "i-db0",
        )

    private val clusterState =
        ClusterState(
            name = "test-cluster",
            hosts = mutableMapOf(ServerType.Database to listOf(dbHost)),
        )

    @BeforeEach
    fun setup() {
        resolver = DefaultKitEndpointResolver(KitEndpointHost { selector, _ -> error("unexpected pod query for $selector") })
    }

    private fun writeKitYaml(
        kitName: String,
        yaml: String,
    ): File {
        val kitDir = File(workspaceDir, kitName).also { it.mkdirs() }
        File(kitDir, "kit.yaml").writeText(yaml)
        return kitDir
    }

    @Test
    fun `jdbc endpoint produces TARGET_JDBC vars`() {
        val kitDir =
            writeKitYaml(
                "clickhouse",
                """
                name: clickhouse
                capabilities:
                  - type: sql
                    user: default
                    driver-class: com.clickhouse.jdbc.ClickHouseDriver
                endpoints:
                  - name: JDBC
                    node-type: db
                    port: 30123
                    type: jdbc
                    scheme: clickhouse
                    path: /default?compress=0
                """.trimIndent(),
            )

        val vars = resolver.resolveTargetVars(kitDir, clusterState)

        assertThat(vars["TARGET_JDBC_URL"]).isEqualTo("jdbc:clickhouse://10.0.1.5:30123/default?compress=0")
        assertThat(vars["TARGET_JDBC_USER"]).isEqualTo("default")
        assertThat(vars["TARGET_JDBC_DRIVER"]).isEqualTo("com.clickhouse.jdbc.ClickHouseDriver")
    }

    @Test
    fun cqlTargetServedOnTwoNodesInjectsBothHostsSorted() {
        val kitDir =
            writeKitYaml(
                "ferrosa",
                """
                name: ferrosa
                endpoints:
                  - name: CQL
                    node-type: db
                    port: 9042
                    type: cql
                """.trimIndent(),
            )
        val twoNodes =
            clusterState.copy(
                hosts =
                    mapOf(
                        ServerType.Database to
                            listOf(
                                dbHost.copy(alias = "db0", privateIp = "10.0.1.6"),
                                dbHost.copy(alias = "db1", privateIp = "10.0.1.5"),
                            ),
                    ),
            )

        val vars = resolver.resolveTargetVars(kitDir, twoNodes)

        assertThat(vars).containsEntry("TARGET_CQL_HOSTS", "10.0.1.5,10.0.1.6")
    }

    @Test
    fun `postgresql endpoint produces TARGET_PG vars`() {
        val kitDir =
            writeKitYaml(
                "mydb",
                """
                name: mydb
                capabilities:
                  - type: sql
                    user: bench
                endpoints:
                  - name: PostgreSQL wire
                    node-type: db
                    port: 5432
                    type: postgresql
                    database: benchdb
                """.trimIndent(),
            )

        val vars = resolver.resolveTargetVars(kitDir, clusterState)

        assertThat(vars["TARGET_PG_HOST"]).isEqualTo("10.0.1.5")
        assertThat(vars["TARGET_PG_PORT"]).isEqualTo("5432")
        assertThat(vars["TARGET_PG_USER"]).isEqualTo("bench")
        assertThat(vars["TARGET_PG_DATABASE"]).isEqualTo("benchdb")
    }

    @Test
    fun `mysql endpoint produces TARGET_MYSQL vars`() {
        val kitDir =
            writeKitYaml(
                "tidb",
                """
                name: tidb
                capabilities:
                  - type: sql
                    user: root
                endpoints:
                  - name: MySQL wire
                    node-type: db
                    port: 4000
                    type: mysql
                    database: test
                """.trimIndent(),
            )

        val vars = resolver.resolveTargetVars(kitDir, clusterState)

        assertThat(vars["TARGET_MYSQL_HOST"]).isEqualTo("10.0.1.5")
        assertThat(vars["TARGET_MYSQL_PORT"]).isEqualTo("4000")
        assertThat(vars["TARGET_MYSQL_USER"]).isEqualTo("root")
        assertThat(vars["TARGET_MYSQL_DATABASE"]).isEqualTo("test")
    }

    @Test
    fun `multiple endpoint types all injected`() {
        val kitDir =
            writeKitYaml(
                "multidb",
                """
                name: multidb
                capabilities:
                  - type: sql
                    user: admin
                endpoints:
                  - name: JDBC
                    node-type: db
                    port: 5432
                    type: jdbc
                    scheme: postgresql
                  - name: PG wire
                    node-type: db
                    port: 5432
                    type: postgresql
                    database: mydb
                """.trimIndent(),
            )

        val vars = resolver.resolveTargetVars(kitDir, clusterState)

        assertThat(vars).containsKey("TARGET_JDBC_URL")
        assertThat(vars).containsKey("TARGET_PG_HOST")
    }

    /**
     * A target with no kit.yaml (no directory, or a directory without the file) fails a phase fast
     * with the kit and the file named, as an unreadable file does; a teardown phase gets no vars.
     */
    @ParameterizedTest(name = "directory exists: {0}")
    @ValueSource(booleans = [false, true])
    fun targetWithoutKitYamlFailsAPhaseAndGivesTeardownNoVars(directoryExists: Boolean) {
        val kitDir = File(workspaceDir, "doesnotexist")
        if (directoryExists) kitDir.mkdirs()

        assertThatThrownBy { resolver.resolveTargetVars(kitDir, clusterState, UnservedEndpoints.FAIL) }
            .isInstanceOf(ConfigurationException::class.java)
            .hasMessage("Target kit 'doesnotexist' is not installed: ${File(kitDir, "kit.yaml").path} does not exist")
        assertThat(resolver.resolveTargetVars(kitDir, clusterState, UnservedEndpoints.OMIT)).isEmpty()
    }

    /** A target kit.yaml that does not decode fails with the kit and the file named, never with no vars. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["this: is: not: valid: yaml: {{{{", "name: broken\nnot-a-field: 1"])
    fun unreadableTargetKitYamlFailsNamingKitAndFile(content: String) {
        val kitDir = File(workspaceDir, "broken").also { it.mkdirs() }
        val configFile = File(kitDir, "kit.yaml").also { it.writeText(content) }

        assertThatThrownBy { resolver.resolveTargetVars(kitDir, clusterState) }
            .isInstanceOf(ConfigurationException::class.java)
            .hasMessageContaining("Target kit 'broken'")
            .hasMessageContaining(configFile.path)
    }

    /** A teardown phase still runs against a target whose kit.yaml does not decode, with none of its vars. */
    @Test
    fun unreadableTargetKitYamlInTeardownGivesNoVars() {
        val kitDir = File(workspaceDir, "broken").also { it.mkdirs() }
        File(kitDir, "kit.yaml").writeText("this: is: not: valid: yaml: {{{{")

        assertThat(resolver.resolveTargetVars(kitDir, clusterState, UnservedEndpoints.OMIT)).isEmpty()
    }

    @Test
    fun `endpoint whose node type has no nodes in cluster state is skipped`() {
        val kitDir =
            writeKitYaml(
                "appkit",
                """
                name: appkit
                endpoints:
                  - name: HTTP
                    node-type: app
                    port: 8080
                    type: http
                """.trimIndent(),
            )
        // clusterState has no app/stress nodes

        val vars = resolver.resolveTargetVars(kitDir, clusterState)

        assertThat(vars).doesNotContainKey("TARGET_HTTP_URL")
    }

    @Test
    fun `http endpoint produces TARGET_HTTP_URL`() {
        val appHost =
            ClusterHost(
                publicIp = "2.3.4.5",
                privateIp = "10.0.2.5",
                alias = "app0",
                availabilityZone = "us-west-2a",
                instanceId = "i-app0",
            )
        val stateWithApp =
            ClusterState(
                name = "test-cluster",
                hosts = mutableMapOf(ServerType.Stress to listOf(appHost)),
            )
        val kitDir =
            writeKitYaml(
                "presto",
                """
                name: presto
                endpoints:
                  - name: HTTP
                    node-type: app
                    port: 8080
                    type: http
                """.trimIndent(),
            )

        val vars = resolver.resolveTargetVars(kitDir, stateWithApp)

        assertThat(vars["TARGET_HTTP_URL"]).isEqualTo("http://10.0.2.5:8080")
    }

    @Test
    fun `no sql capability produces empty user and driver`() {
        val kitDir =
            writeKitYaml(
                "noauth",
                """
                name: noauth
                endpoints:
                  - name: JDBC
                    node-type: db
                    port: 5432
                    type: jdbc
                    scheme: postgresql
                """.trimIndent(),
            )

        val vars = resolver.resolveTargetVars(kitDir, clusterState)

        assertThat(vars["TARGET_JDBC_USER"]).isEmpty()
        assertThat(vars["TARGET_JDBC_DRIVER"]).isEmpty()
    }

    // #1224: a hostPort endpoint is served only on the node that runs its pod.

    private val appHosts =
        ClusterState(
            name = "test-cluster",
            hosts =
                mutableMapOf(
                    ServerType.Stress to
                        listOf(
                            dbHost.copy(alias = "app0", privateIp = "10.0.2.5", instanceId = "i-app0"),
                            dbHost.copy(alias = "app1", privateIp = "10.0.2.6", instanceId = "i-app1"),
                        ),
                ),
        )

    private fun prestoKit(): File =
        writeKitYaml(
            "presto",
            """
            name: presto
            runtime:
              type: helm
              namespace: analytics
            endpoints:
              - name: JDBC
                node-type: app
                port: 8080
                type: jdbc
                scheme: presto
                pod-selector: "app.kubernetes.io/name=${'$'}{KIT_NAME},app.kubernetes.io/component=coordinator"
            """.trimIndent(),
        )

    private fun coordinator(
        hostIp: String,
        ready: String = "1/1",
    ) = KubernetesPod(
        namespace = "analytics",
        name = "presto-coordinator-0",
        status = "Running",
        ready = ready,
        restarts = 0,
        age = Duration.ofMinutes(1),
        hostIp = hostIp,
    )

    @Test
    fun `a pod-selector endpoint targets the node that runs its pod, not the first node`() {
        val queries = mutableListOf<Pair<String, String>>()
        val podResolver =
            DefaultKitEndpointResolver(
                KitEndpointHost { selector, namespace ->
                    queries += selector to namespace
                    Result.success(listOf(coordinator("10.0.2.6")))
                },
            )

        val vars = podResolver.resolveTargetVars(prestoKit(), appHosts)

        assertThat(vars["TARGET_JDBC_URL"]).isEqualTo("jdbc:presto://10.0.2.6:8080")
        assertThat(queries)
            .containsExactly("app.kubernetes.io/name=presto,app.kubernetes.io/component=coordinator" to "analytics")
    }

    @Test
    fun `endpoints that share a pod selector are looked up once and target the same node`() {
        val kitDir =
            writeKitYaml(
                "presto",
                """
                name: presto
                endpoints:
                  - name: UI
                    node-type: app
                    port: 8080
                    type: http
                    pod-selector: "app=${'$'}{KIT_NAME}"
                  - name: JDBC
                    node-type: app
                    port: 8080
                    type: jdbc
                    scheme: presto
                    pod-selector: "app=${'$'}{KIT_NAME}"
                """.trimIndent(),
            )
        val answers = ArrayDeque(listOf(listOf(coordinator("10.0.2.6")), listOf(coordinator("10.0.2.5"))))
        var queries = 0
        val podResolver =
            DefaultKitEndpointResolver(
                KitEndpointHost { _, _ ->
                    queries++
                    Result.success(answers.removeFirst())
                },
            )

        val vars = podResolver.resolveTargetVars(kitDir, appHosts)

        assertThat(queries).isEqualTo(1)
        assertThat(vars["TARGET_HTTP_URL"]).isEqualTo("http://10.0.2.6:8080")
        assertThat(vars["TARGET_JDBC_URL"]).isEqualTo("jdbc:presto://10.0.2.6:8080")
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unservedCases")
    fun `a pod-selector endpoint no pod serves fails, naming the target, the endpoint, the selector and the reason`(
        case: String,
        pods: Result<List<KubernetesPod>>,
        state: ClusterState?,
        reason: String,
    ) {
        val podResolver = DefaultKitEndpointResolver(KitEndpointHost { _, _ -> pods })

        assertThatThrownBy { podResolver.resolveTargetVars(prestoKit(), state ?: appHosts) }
            .`as`(case)
            .isInstanceOfSatisfying(TargetEndpointNotServedException::class.java) { e ->
                assertThat(e.targetKit).isEqualTo("presto")
                assertThat(e.endpointName).isEqualTo("JDBC")
                assertThat(e.reason).isEqualTo(reason)
                assertThat(e.message).contains("'presto start'", "'presto status'")
            }
    }

    companion object {
        private const val SELECTOR = "app.kubernetes.io/name=presto,app.kubernetes.io/component=coordinator"

        private fun pod(
            hostIp: String,
            ready: String = "1/1",
        ) = KubernetesPod("analytics", "presto-coordinator-0", "Running", ready, 0, Duration.ofMinutes(1), hostIp = hostIp)

        @JvmStatic
        fun unservedCases(): List<Arguments> =
            listOf(
                Arguments.of(
                    "the pod is not ready",
                    Result.success(listOf(pod("10.0.2.6", ready = "0/1"))),
                    null,
                    "no running, ready pod matches $SELECTOR in namespace analytics",
                ),
                Arguments.of(
                    "no pod",
                    Result.success(emptyList<KubernetesPod>()),
                    null,
                    "no running, ready pod matches $SELECTOR in namespace analytics",
                ),
                Arguments.of(
                    "the pod query fails",
                    Result.failure<List<KubernetesPod>>(IllegalStateException("connection refused")),
                    null,
                    "cannot list the pods matching $SELECTOR in namespace analytics: connection refused",
                ),
                Arguments.of(
                    "the pod runs on a node of another type",
                    Result.success(listOf(pod("10.0.9.9"))),
                    null,
                    "the pods matching $SELECTOR in namespace analytics run on 10.0.9.9, which is not a node of type app",
                ),
                Arguments.of(
                    "the cluster has no node of the type",
                    Result.success(listOf(pod("10.0.2.6"))),
                    ClusterState(name = "test-cluster", hosts = mutableMapOf()),
                    "No app nodes found in cluster state. Is the cluster running?",
                ),
            )
    }
}
