package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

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
}

/**
 * Tests for KitEndpoint.toTargetVars — ensures each endpoint type produces the correct TARGET_* vars.
 */
class KitEndpointToTargetVarsTest {
    private val sqlCap = KitCapability(type = "sql", user = "bench", driverClass = "com.example.Driver")

    private fun endpoint(
        type: KitEndpoint.EndpointType,
        port: Int = 5432,
        scheme: String = "",
        path: String = "",
        database: String = "testdb",
    ) = KitEndpoint(name = "test", nodeType = "db", port = port, type = type, scheme = scheme, path = path, database = database)

    @Test
    fun `jdbc endpoint produces TARGET_JDBC vars`() {
        val vars =
            endpoint(
                KitEndpoint.EndpointType.JDBC,
                port = 8123,
                scheme = "clickhouse",
                path = "/default",
            ).toTargetVars("10.0.0.1", sqlCap)
        assertThat(vars["TARGET_JDBC_URL"]).isEqualTo("jdbc:clickhouse://10.0.0.1:8123/default")
        assertThat(vars["TARGET_JDBC_USER"]).isEqualTo("bench")
        assertThat(vars["TARGET_JDBC_DRIVER"]).isEqualTo("com.example.Driver")
    }

    @Test
    fun `postgresql endpoint produces TARGET_PG vars`() {
        val vars = endpoint(KitEndpoint.EndpointType.POSTGRESQL, port = 5432, database = "benchdb").toTargetVars("10.0.0.2", sqlCap)
        assertThat(vars["TARGET_PG_HOST"]).isEqualTo("10.0.0.2")
        assertThat(vars["TARGET_PG_PORT"]).isEqualTo("5432")
        assertThat(vars["TARGET_PG_USER"]).isEqualTo("bench")
        assertThat(vars["TARGET_PG_DATABASE"]).isEqualTo("benchdb")
    }

    @Test
    fun `mysql endpoint produces TARGET_MYSQL vars`() {
        val vars = endpoint(KitEndpoint.EndpointType.MYSQL, port = 3306, database = "sbtest").toTargetVars("10.0.0.3", sqlCap)
        assertThat(vars["TARGET_MYSQL_HOST"]).isEqualTo("10.0.0.3")
        assertThat(vars["TARGET_MYSQL_PORT"]).isEqualTo("3306")
        assertThat(vars["TARGET_MYSQL_USER"]).isEqualTo("bench")
        assertThat(vars["TARGET_MYSQL_DATABASE"]).isEqualTo("sbtest")
    }

    @Test
    fun `http endpoint produces TARGET_HTTP_URL`() {
        val vars = endpoint(KitEndpoint.EndpointType.HTTP, port = 8080, database = "").toTargetVars("10.0.0.4", null)
        assertThat(vars["TARGET_HTTP_URL"]).isEqualTo("http://10.0.0.4:8080")
    }

    @Test
    fun `native endpoint produces TARGET_NATIVE vars`() {
        val vars = endpoint(KitEndpoint.EndpointType.NATIVE, port = 30900, database = "default").toTargetVars("10.0.1.5", sqlCap)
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
        val vars = endpoint(KitEndpoint.EndpointType.NATIVE, port = 30900).toTargetVars("10.0.1.5", null)
        assertThat(vars).containsEntry("TARGET_NATIVE_USER", "")
    }

    @Test
    fun `https and cql endpoints produce no vars`() {
        assertThat(endpoint(KitEndpoint.EndpointType.HTTPS).toTargetVars("10.0.0.5", sqlCap)).isEmpty()
        assertThat(endpoint(KitEndpoint.EndpointType.CQL).toTargetVars("10.0.0.5", sqlCap)).isEmpty()
    }

    @Test
    fun `null sql capability produces empty user and driver`() {
        val vars = endpoint(KitEndpoint.EndpointType.JDBC, scheme = "postgresql").toTargetVars("10.0.0.6", null)
        assertThat(vars["TARGET_JDBC_USER"]).isEmpty()
        assertThat(vars["TARGET_JDBC_DRIVER"]).isEmpty()
    }
}
