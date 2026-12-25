package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class KitConfigTest {
    private fun parse(yaml: String): KitConfig = installConfigYaml.decodeFromString(KitConfig.serializer(), yaml)

    @Test
    fun `parses minimal config with only required fields`() {
        val config = parse("name: mydb")
        assertThat(config.name).isEqualTo("mydb")
        assertThat(config.description).isEmpty()
        assertThat(config.collisionCheck).isEqualTo(CollisionCheck.NONE)
        assertThat(config.args).isEmpty()
    }

    @Test
    fun `parses full config with all top-level fields`() {
        val yaml =
            """
            name: clickhouse
            description: Install ClickHouse kit
            collision-check: true
            args: []
            """.trimIndent()
        val config = parse(yaml)
        assertThat(config.name).isEqualTo("clickhouse")
        assertThat(config.description).isEqualTo("Install ClickHouse kit")
        assertThat(config.collisionCheck.guards(Constants.Kit.PHASE_START)).isTrue()
    }

    /**
     * `collision-check` is a boolean or a map of phase to boolean (typed-install-steps: "Collision
     * detection is configurable per phase"). The boolean keeps its meaning for every existing kit:
     * `true` refuses a second `install` and a `start` while the kit runs.
     */
    @Nested
    inner class CollisionCheckForms {
        private fun collisionCheck(value: String): CollisionCheck = parse("name: mydb\ncollision-check: $value").collisionCheck

        private fun guardedPhases(check: CollisionCheck): List<String> =
            listOf(Constants.Kit.PHASE_INSTALL, Constants.Kit.PHASE_START, Constants.Kit.PHASE_STOP, Constants.Kit.PHASE_UNINSTALL)
                .filter { check.guards(it) }

        @Test
        fun `true guards install and start`() {
            assertThat(guardedPhases(collisionCheck("true"))).containsExactly(Constants.Kit.PHASE_INSTALL, Constants.Kit.PHASE_START)
        }

        @Test
        fun `false guards nothing`() {
            assertThat(guardedPhases(collisionCheck("false"))).isEmpty()
        }

        @Test
        fun `a phase map guards the phases set to true and no other`() {
            assertThat(guardedPhases(collisionCheck("{start: true, install: false}"))).containsExactly(Constants.Kit.PHASE_START)
            assertThat(guardedPhases(collisionCheck("{install: true}"))).containsExactly(Constants.Kit.PHASE_INSTALL)
        }

        @Test
        fun `a phase map in block style decodes like the flow style`() {
            val config =
                parse(
                    """
                    name: mydb
                    collision-check:
                      start: true
                      install: false
                    """.trimIndent(),
                )

            assertThat(guardedPhases(config.collisionCheck)).containsExactly(Constants.Kit.PHASE_START)
        }

        @Test
        fun `every form writes back to kit yaml and reads back the same`() {
            val forms = listOf(CollisionCheck.NONE, CollisionCheck.ENABLED, CollisionCheck(setOf(Constants.Kit.PHASE_START)))

            assertThat(forms).allSatisfy { form ->
                val yaml = installConfigYaml.encodeToString(KitConfig.serializer(), KitConfig(name = "mydb", collisionCheck = form))
                assertThat(parse(yaml).collisionCheck).isEqualTo(form)
            }
        }

        @Test
        fun `a phase that has no collision check is rejected`() {
            assertThatThrownBy { collisionCheck("{stop: true}") }.hasStackTraceContaining("stop")
        }

        @Test
        fun `a value that is neither a boolean nor a phase map is rejected`() {
            assertThatThrownBy { collisionCheck("sometimes") }.hasStackTraceContaining("collision-check")
            assertThatThrownBy { collisionCheck("{start: maybe}") }.hasStackTraceContaining("start")
        }
    }

    @Test
    fun `parses arg with all fields`() {
        val yaml =
            """
            name: mydb
            args:
              - flag: --storage-size
                variable: STORAGE_SIZE
                description: PVC storage size
                required: true
                type: string
                default: 100Gi
            """.trimIndent()
        val config = parse(yaml)
        assertThat(config.args).hasSize(1)
        val arg = config.args[0]
        assertThat(arg.flag).isEqualTo("--storage-size")
        assertThat(arg.variable).isEqualTo("STORAGE_SIZE")
        assertThat(arg.description).isEqualTo("PVC storage size")
        assertThat(arg.required).isTrue()
        assertThat(arg.type).isEqualTo(KitArgSpec.ArgType.STRING)
        assertThat(arg.default).isEqualTo("100Gi")
    }

    @Test
    fun `arg optional fields default correctly`() {
        val yaml =
            """
            name: mydb
            args:
              - flag: --replicas
                variable: REPLICAS
            """.trimIndent()
        val arg = parse(yaml).args[0]
        assertThat(arg.description).isEmpty()
        assertThat(arg.required).isFalse()
        assertThat(arg.type).isEqualTo(KitArgSpec.ArgType.STRING)
        assertThat(arg.default).isEmpty()
    }

    @Test
    fun `parses all arg types`() {
        val yaml =
            """
            name: mydb
            args:
              - flag: --str
                variable: STR
                type: string
              - flag: --flag
                variable: FLAG
                type: boolean
              - flag: --ratio
                variable: RATIO
                type: float
              - flag: --count
                variable: COUNT
                type: int
            """.trimIndent()
        val types = parse(yaml).args.map { it.type }
        assertThat(types).containsExactly(
            KitArgSpec.ArgType.STRING,
            KitArgSpec.ArgType.BOOLEAN,
            KitArgSpec.ArgType.FLOAT,
            KitArgSpec.ArgType.INT,
        )
    }

    @Test
    fun `parses multiple args preserving order`() {
        val yaml =
            """
            name: mydb
            args:
              - flag: --first
                variable: FIRST
              - flag: --second
                variable: SECOND
              - flag: --third
                variable: THIRD
            """.trimIndent()
        val flags = parse(yaml).args.map { it.flag }
        assertThat(flags).containsExactly("--first", "--second", "--third")
    }

    // -- Kit-ref args: prefix and endpoint-match ------------------------------

    private fun kitRefKit(vararg args: String): String =
        "name: bench\nargs:\n" +
            args.joinToString("\n") { it.trimIndent().prependIndent("  ") }

    @Test
    fun kitRefArgsParsePrefixAndEndpointMatch() {
        val config =
            parse(
                kitRefKit(
                    """
                    - flag: --target
                      variable: TARGET
                      type: kit-ref
                    """,
                    """
                    - flag: --visibility
                      variable: VISIBILITY
                      type: kit-ref
                      prefix: VISIBILITY
                      endpoint-match: any
                    """,
                ),
            )

        assertThat(config.kitRefArgs.map { Triple(it.flag, it.prefix, it.endpointMatch) }).containsExactly(
            Triple("--target", "TARGET", KitArgSpec.EndpointMatch.ALL),
            Triple("--visibility", "VISIBILITY", KitArgSpec.EndpointMatch.ANY),
        )
        assertThat(config.targetPrefixedKitRefArg?.flag).isEqualTo("--target")
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["visibility", "1X", "V-1", "STORE", "KIT", "CLUSTER"])
    fun rejectsInvalidKitRefPrefix(prefix: String) {
        val yaml =
            kitRefKit(
                """
                - flag: --visibility
                  variable: VISIBILITY
                  type: kit-ref
                  prefix: "$prefix"
                """,
            )

        assertThatThrownBy { parse(yaml) }.hasStackTraceContaining("has prefix '$prefix'")
    }

    @Test
    fun rejectsDuplicateKitRefPrefix() {
        val yaml =
            kitRefKit(
                """
                - flag: --a
                  variable: A
                  type: kit-ref
                  prefix: STOREA
                """,
                """
                - flag: --b
                  variable: B
                  type: kit-ref
                  prefix: STOREA
                """,
            )

        assertThatThrownBy { parse(yaml) }.hasStackTraceContaining("share the prefix 'STOREA'")
    }

    @Test
    fun rejectsTwoTargetPrefixedArgs() {
        val yaml =
            kitRefKit(
                """
                - flag: --target
                  variable: TARGET
                  type: kit-ref
                """,
                """
                - flag: --other
                  variable: OTHER
                  type: kit-ref
                """,
            )

        assertThatThrownBy { parse(yaml) }.hasStackTraceContaining("share the prefix 'TARGET'")
    }

    @Test
    fun helmStepParsesWaitAndTimeout() {
        val yaml =
            """
            name: chart-kit
            start:
              - type: helm
                chart: repo/chart
                release: r
                wait: true
                timeout: 15m
            """.trimIndent()

        val step = parse(yaml).start.single() as InstallStep.Helm

        assertThat(step.wait).isTrue()
        assertThat(step.timeout).isEqualTo("15m")
    }
}

/**
 * Tests for [KitEndpoint.toVars]: each endpoint type produces the `<prefix>_*` vars a kit-ref
 * target gives the kit that names it.
 */
class EndpointVarsTest {
    private val sqlCap = KitCapability(type = "sql", user = "bench", driverClass = "com.example.Driver")

    private fun endpoint(
        type: KitEndpoint.EndpointType,
        port: Int = 5432,
        scheme: String = "",
        path: String = "",
        database: String = "testdb",
        datacenter: String = "",
    ) = KitEndpoint(
        name = "test",
        nodeType = "db",
        port = port,
        type = type,
        scheme = scheme,
        path = path,
        database = database,
        datacenter = datacenter,
    )

    private fun KitEndpoint.targetVars(
        ip: String,
        cap: KitCapability?,
    ) = toVars(Constants.Kit.DEFAULT_KIT_REF_PREFIX, listOf(ip), cap)

    @Test
    fun `jdbc endpoint produces TARGET_JDBC vars`() {
        val vars =
            endpoint(
                KitEndpoint.EndpointType.JDBC,
                port = 8123,
                scheme = "clickhouse",
                path = "/default",
            ).targetVars("10.0.0.1", sqlCap)
        assertThat(vars["TARGET_JDBC_URL"]).isEqualTo("jdbc:clickhouse://10.0.0.1:8123/default")
        assertThat(vars["TARGET_JDBC_USER"]).isEqualTo("bench")
        assertThat(vars["TARGET_JDBC_DRIVER"]).isEqualTo("com.example.Driver")
    }

    @Test
    fun `postgresql endpoint produces TARGET_PG vars`() {
        val vars = endpoint(KitEndpoint.EndpointType.POSTGRESQL, port = 5432, database = "benchdb").targetVars("10.0.0.2", sqlCap)
        assertThat(vars["TARGET_PG_HOST"]).isEqualTo("10.0.0.2")
        assertThat(vars["TARGET_PG_PORT"]).isEqualTo("5432")
        assertThat(vars["TARGET_PG_USER"]).isEqualTo("bench")
        assertThat(vars["TARGET_PG_DATABASE"]).isEqualTo("benchdb")
    }

    @Test
    fun `mysql endpoint produces TARGET_MYSQL vars`() {
        val vars = endpoint(KitEndpoint.EndpointType.MYSQL, port = 3306, database = "sbtest").targetVars("10.0.0.3", sqlCap)
        assertThat(vars["TARGET_MYSQL_HOST"]).isEqualTo("10.0.0.3")
        assertThat(vars["TARGET_MYSQL_PORT"]).isEqualTo("3306")
        assertThat(vars["TARGET_MYSQL_USER"]).isEqualTo("bench")
        assertThat(vars["TARGET_MYSQL_DATABASE"]).isEqualTo("sbtest")
    }

    @Test
    fun `http endpoint produces TARGET_HTTP_URL`() {
        val vars = endpoint(KitEndpoint.EndpointType.HTTP, port = 8080, database = "").targetVars("10.0.0.4", null)
        assertThat(vars["TARGET_HTTP_URL"]).isEqualTo("http://10.0.0.4:8080")
    }

    @Test
    fun `native endpoint produces TARGET_NATIVE vars`() {
        val vars = endpoint(KitEndpoint.EndpointType.NATIVE, port = 30900, database = "default").targetVars("10.0.1.5", sqlCap)
        assertThat(vars).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                "TARGET_NATIVE_HOST" to "10.0.1.5",
                "TARGET_NATIVE_PORT" to "30900",
                "TARGET_NATIVE_USER" to "bench",
                "TARGET_NATIVE_DATABASE" to "default",
            ),
        )
    }

    @Test
    fun `native endpoint on a target with no sql capability has an empty user`() {
        val vars = endpoint(KitEndpoint.EndpointType.NATIVE, port = 30900).targetVars("10.0.1.5", null)
        assertThat(vars).containsEntry("TARGET_NATIVE_USER", "")
    }

    @Test
    fun httpsStillEmitsNothing() {
        assertThat(endpoint(KitEndpoint.EndpointType.HTTPS).targetVars("10.0.0.5", sqlCap)).isEmpty()
    }

    @Test
    fun cqlEndpointEmitsSortedHostsPortDatacenter() {
        val vars =
            endpoint(KitEndpoint.EndpointType.CQL, port = 9042, datacenter = "dc1")
                .toVars(Constants.Kit.DEFAULT_KIT_REF_PREFIX, listOf("10.0.1.6", "10.0.1.5"), null)
        assertThat(vars).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                "TARGET_CQL_HOSTS" to "10.0.1.5,10.0.1.6",
                "TARGET_CQL_PORT" to "9042",
                "TARGET_CQL_DATACENTER" to "dc1",
            ),
        )
    }

    @Test
    fun cqlBlankDatacenterOmitsVar() {
        val vars = endpoint(KitEndpoint.EndpointType.CQL, port = 9042).targetVars("10.0.1.5", null)
        assertThat(vars).containsOnlyKeys("TARGET_CQL_HOSTS", "TARGET_CQL_PORT")
    }

    @Test
    fun opensearchEndpointEmitsUrlAndEmptySigning() {
        val vars = endpoint(KitEndpoint.EndpointType.OPENSEARCH, port = 30920).targetVars("10.0.1.5", null)
        assertThat(vars).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                "TARGET_OPENSEARCH_URL" to "http://10.0.1.5:30920",
                "TARGET_OPENSEARCH_SIGNING" to "",
                "TARGET_OPENSEARCH_REGION" to "",
            ),
        )
    }

    @Test
    fun opensearchEndpointUrlCarriesSchemeAndPath() {
        val vars = endpoint(KitEndpoint.EndpointType.OPENSEARCH, port = 30920, scheme = "https", path = "/os").targetVars("10.0.1.5", null)
        assertThat(vars).containsEntry("TARGET_OPENSEARCH_URL", "https://10.0.1.5:30920/os")
    }

    @Test
    fun prefixAppliesToPgVars() {
        val vars = endpoint(KitEndpoint.EndpointType.POSTGRESQL).toVars("VISIBILITY", listOf("10.0.0.2"), sqlCap)
        assertThat(vars).containsEntry("VISIBILITY_PG_HOST", "10.0.0.2")
        assertThat(vars.keys).allSatisfy { assertThat(it).startsWith("VISIBILITY_") }
    }

    @Test
    fun reservedAndKitCqlShareKeys() {
        val hosts = listOf("10.0.1.6", "10.0.1.5")
        val reserved = EndpointVars.cql("TARGET", hosts, 9042, "us-west-2")
        val kit = endpoint(KitEndpoint.EndpointType.CQL, port = 9042, datacenter = "us-west-2").toVars("TARGET", hosts, null)
        assertThat(reserved).isEqualTo(kit)
    }

    @Test
    fun `null sql capability produces empty user and driver`() {
        val vars = endpoint(KitEndpoint.EndpointType.JDBC, scheme = "postgresql").targetVars("10.0.0.6", null)
        assertThat(vars["TARGET_JDBC_USER"]).isEmpty()
        assertThat(vars["TARGET_JDBC_DRIVER"]).isEmpty()
    }
}
