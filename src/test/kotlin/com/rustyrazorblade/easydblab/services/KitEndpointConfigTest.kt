package com.rustyrazorblade.easydblab.services

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** How kit.yaml decodes endpoints of every type, including the wire-protocol ones, and the runtime block. */
class KitEndpointConfigTest {
    private fun parse(yaml: String): KitConfig = installConfigYaml.decodeFromString(KitConfig.serializer(), yaml)

    @Test
    fun `endpoints default to empty list when not declared`() {
        val config = parse("name: mydb")
        assertThat(config.endpoints).isEmpty()
    }

    @Test
    fun `runtime defaults to null when not declared`() {
        val config = parse("name: mydb")
        assertThat(config.runtime).isNull()
    }

    @Test
    fun `parses endpoints with all endpoint types`() {
        val config =
            parse(
                """
                name: presto
                endpoints:
                  - name: "Presto UI"
                    node-type: app
                    port: 8080
                    type: http
                  - name: "JDBC"
                    node-type: app
                    port: 8080
                    type: jdbc
                    scheme: presto
                    path: /cassandra
                  - name: "Native"
                    node-type: db
                    port: 9000
                    type: native
                  - name: "CQL"
                    node-type: db
                    port: 9042
                    type: cql
                  - name: "HTTPS"
                    node-type: control
                    port: 443
                    type: https
                  - name: "Kafka"
                    node-type: db
                    port: 9092
                    type: kafka
                """.trimIndent(),
            )
        assertThat(config.endpoints).hasSize(6)
        assertThat(config.endpoints[0].name).isEqualTo("Presto UI")
        assertThat(config.endpoints[0].nodeType).isEqualTo("app")
        assertThat(config.endpoints[0].port).isEqualTo(8080)
        assertThat(config.endpoints[0].type).isEqualTo(KitEndpoint.EndpointType.HTTP)
        assertThat(config.endpoints[1].type).isEqualTo(KitEndpoint.EndpointType.JDBC)
        assertThat(config.endpoints[1].scheme).isEqualTo("presto")
        assertThat(config.endpoints[1].path).isEqualTo("/cassandra")
        assertThat(config.endpoints[2].type).isEqualTo(KitEndpoint.EndpointType.NATIVE)
        assertThat(config.endpoints[3].type).isEqualTo(KitEndpoint.EndpointType.CQL)
        assertThat(config.endpoints[4].type).isEqualTo(KitEndpoint.EndpointType.HTTPS)
        assertThat(config.endpoints[5].type).isEqualTo(KitEndpoint.EndpointType.KAFKA)
    }

    @Test
    fun `kafka endpoint formatUrl returns host colon port with no scheme`() {
        listOf(
            Triple("Kafka Internal", 9092, "10.0.0.5"),
            Triple("Kafka External", 30092, "100.64.1.2"),
        ).forEach { (name, port, ip) ->
            val endpoint =
                KitEndpoint(
                    name = name,
                    nodeType = "db",
                    port = port,
                    type = KitEndpoint.EndpointType.KAFKA,
                )
            assertThat(endpoint.formatUrl(ip)).isEqualTo("$ip:$port")
        }
    }

    @Test
    fun `formatUrl port override replaces the port for every url-bearing endpoint type`() {
        data class Case(
            val type: KitEndpoint.EndpointType,
            val expectedDefault: String,
            val expectedOverride: String,
        )

        val ip = "10.0.1.10"
        val declaredPort = 8080
        val overridePort = 54321
        val cases =
            listOf(
                Case(KitEndpoint.EndpointType.HTTP, "http://$ip:$declaredPort/p", "http://$ip:$overridePort/p"),
                Case(KitEndpoint.EndpointType.HTTPS, "https://$ip:$declaredPort/p", "https://$ip:$overridePort/p"),
                Case(KitEndpoint.EndpointType.JDBC, "jdbc:presto://$ip:$declaredPort/p", "jdbc:presto://$ip:$overridePort/p"),
                Case(KitEndpoint.EndpointType.NATIVE, "$ip:$declaredPort", "$ip:$overridePort"),
                Case(KitEndpoint.EndpointType.CQL, "$ip:$declaredPort", "$ip:$overridePort"),
                Case(KitEndpoint.EndpointType.KAFKA, "$ip:$declaredPort", "$ip:$overridePort"),
                Case(KitEndpoint.EndpointType.POSTGRESQL, "postgresql://$ip:$declaredPort/db", "postgresql://$ip:$overridePort/db"),
                Case(KitEndpoint.EndpointType.MYSQL, "mysql://$ip:$declaredPort/db", "mysql://$ip:$overridePort/db"),
            )

        cases.forEach { case ->
            val endpoint =
                KitEndpoint(
                    name = "test",
                    nodeType = "db",
                    port = declaredPort,
                    type = case.type,
                    scheme = "presto",
                    path = "/p",
                    database = "db",
                )
            // Single-arg overload uses the endpoint's declared port.
            assertThat(endpoint.formatUrl(ip)).isEqualTo(case.expectedDefault)
            // Port override substitutes only the port.
            assertThat(endpoint.formatUrl(ip, overridePort)).isEqualTo(case.expectedOverride)
        }
    }

    @Test
    fun `endpoint scheme and path default to empty strings`() {
        val config =
            parse(
                """
                name: mydb
                endpoints:
                  - name: "UI"
                    node-type: app
                    port: 8080
                    type: http
                """.trimIndent(),
            )
        val endpoint = config.endpoints.single()
        assertThat(endpoint.scheme).isEmpty()
        assertThat(endpoint.path).isEmpty()
    }

    @Test
    fun `parses helm runtime block`() {
        val config =
            parse(
                """
                name: presto
                runtime:
                  type: helm
                  release: presto
                  namespace: default
                """.trimIndent(),
            )
        val runtime = requireNotNull(config.runtime) { "runtime should be present" }
        assertThat(runtime.type).isEqualTo(KitRuntime.RuntimeType.HELM)
        assertThat(runtime.release).isEqualTo("presto")
        assertThat(runtime.namespace).isEqualTo("default")
    }

    @Test
    fun `parses pods runtime block with selector`() {
        val config =
            parse(
                """
                name: clickhouse
                runtime:
                  type: pods
                  selector: "clickhouse.altinity.com/chi=clickhouse"
                  namespace: default
                """.trimIndent(),
            )
        val runtime = requireNotNull(config.runtime) { "runtime should be present" }
        assertThat(runtime.type).isEqualTo(KitRuntime.RuntimeType.PODS)
        assertThat(runtime.selector).isEqualTo("clickhouse.altinity.com/chi=clickhouse")
        assertThat(runtime.namespace).isEqualTo("default")
    }

    @Test
    fun `parses deployment and statefulset runtime types`() {
        val deployConfig =
            parse(
                """
                name: mydb
                runtime:
                  type: deployment
                  name: mydb
                  namespace: myns
                """.trimIndent(),
            )
        assertThat(requireNotNull(deployConfig.runtime).type).isEqualTo(KitRuntime.RuntimeType.DEPLOYMENT)

        val ssConfig =
            parse(
                """
                name: mydb
                runtime:
                  type: statefulset
                  name: mydb
                  namespace: myns
                """.trimIndent(),
            )
        assertThat(requireNotNull(ssConfig.runtime).type).isEqualTo(KitRuntime.RuntimeType.STATEFULSET)
    }

    @Test
    fun `runtime namespace defaults to default`() {
        val config =
            parse(
                """
                name: presto
                runtime:
                  type: helm
                  release: presto
                """.trimIndent(),
            )
        assertThat(requireNotNull(config.runtime).namespace).isEqualTo("default")
    }

    @Test
    fun `parses postgresql endpoint with port and database`() {
        val config =
            parse(
                """
                name: mydb
                endpoints:
                  - name: "PostgreSQL wire"
                    node-type: db
                    port: 5432
                    type: postgresql
                    database: mydb
                """.trimIndent(),
            )
        val endpoint = config.endpoints.single()
        assertThat(endpoint.type).isEqualTo(KitEndpoint.EndpointType.POSTGRESQL)
        assertThat(endpoint.port).isEqualTo(5432)
        assertThat(endpoint.database).isEqualTo("mydb")
    }

    @Test
    fun `parses mysql endpoint with port and database`() {
        val config =
            parse(
                """
                name: mydb
                endpoints:
                  - name: "MySQL wire"
                    node-type: db
                    port: 3306
                    type: mysql
                    database: bench
                """.trimIndent(),
            )
        val endpoint = config.endpoints.single()
        assertThat(endpoint.type).isEqualTo(KitEndpoint.EndpointType.MYSQL)
        assertThat(endpoint.port).isEqualTo(3306)
        assertThat(endpoint.database).isEqualTo("bench")
    }

    @Test
    fun `database field defaults to empty string when absent`() {
        val config =
            parse(
                """
                name: mydb
                endpoints:
                  - name: "JDBC"
                    node-type: db
                    port: 30123
                    type: jdbc
                    scheme: clickhouse
                """.trimIndent(),
            )
        assertThat(config.endpoints.single().database).isEmpty()
    }

    @Test
    fun `existing endpoint types unaffected by new types`() {
        val config =
            parse(
                """
                name: mydb
                endpoints:
                  - name: "HTTP"
                    node-type: app
                    port: 8080
                    type: http
                  - name: "JDBC"
                    node-type: db
                    port: 30123
                    type: jdbc
                    scheme: clickhouse
                  - name: "Native"
                    node-type: db
                    port: 9000
                    type: native
                  - name: "CQL"
                    node-type: db
                    port: 9042
                    type: cql
                """.trimIndent(),
            )
        assertThat(config.endpoints.map { it.type }).containsExactly(
            KitEndpoint.EndpointType.HTTP,
            KitEndpoint.EndpointType.JDBC,
            KitEndpoint.EndpointType.NATIVE,
            KitEndpoint.EndpointType.CQL,
        )
    }
}
