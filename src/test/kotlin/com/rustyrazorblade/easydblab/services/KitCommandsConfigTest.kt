package com.rustyrazorblade.easydblab.services

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** How kit.yaml decodes kit-ref args and the commands map, and rejects command args that are reserved or wrongly repeatable. */
class KitCommandsConfigTest {
    private fun parse(yaml: String): KitConfig = installConfigYaml.decodeFromString(KitConfig.serializer(), yaml)

    @Test
    fun `parses kit-ref arg type`() {
        val config =
            parse(
                """
                name: sysbench
                args:
                  - flag: --target
                    variable: TARGET
                    type: kit-ref
                    capability: sql
                    description: Kit to benchmark
                    required: true
                """.trimIndent(),
            )
        val arg = config.args.single()
        assertThat(arg.type).isEqualTo(KitArgSpec.ArgType.KIT_REF)
        assertThat(arg.capability).isEqualTo("sql")
        assertThat(arg.variable).isEqualTo("TARGET")
    }

    @Test
    fun `capability field defaults to empty string when absent`() {
        val config =
            parse(
                """
                name: mydb
                args:
                  - flag: --workers
                    variable: WORKERS
                    type: int
                """.trimIndent(),
            )
        assertThat(config.args.single().capability).isEmpty()
    }

    @Test
    fun `kit-ref endpoints list parses to endpoint types`() {
        val config =
            parse(
                """
                name: clickhouse-benchmark
                args:
                  - flag: --target
                    variable: TARGET
                    type: kit-ref
                    endpoints: [native, http]
                """.trimIndent(),
            )
        assertThat(config.args.single().endpoints).containsExactly(
            KitEndpoint.EndpointType.NATIVE,
            KitEndpoint.EndpointType.HTTP,
        )
    }

    @Test
    fun `unknown type in the endpoints list fails at parse`() {
        assertThatThrownBy {
            parse(
                """
                name: clickhouse-benchmark
                args:
                  - flag: --target
                    variable: TARGET
                    type: kit-ref
                    endpoints: [nativ]
                """.trimIndent(),
            )
        }.hasMessageContaining("nativ")
    }

    @Test
    fun `commands defaults to empty map when not declared`() {
        val config = parse("name: mydb")
        assertThat(config.commands).isEmpty()
    }

    @Test
    fun `parses commands block with description and args`() {
        val config =
            parse(
                """
                name: kafka
                commands:
                  producer-perf:
                    description: "Run producer perf test"
                    args:
                      - flag: --num-records
                        variable: NUM_RECORDS
                        type: int
                        default: "1000000"
                      - flag: --throughput
                        variable: THROUGHPUT
                        type: int
                        default: "-1"
                """.trimIndent(),
            )
        assertThat(config.commands).hasSize(1)
        val cmd = config.commands.getValue("producer-perf")
        assertThat(cmd.description).isEqualTo("Run producer perf test")
        assertThat(cmd.args).hasSize(2)
        assertThat(cmd.args[0].flag).isEqualTo("--num-records")
        assertThat(cmd.args[0].variable).isEqualTo("NUM_RECORDS")
        assertThat(cmd.args[0].type).isEqualTo(KitArgSpec.ArgType.INT)
        assertThat(cmd.args[0].default).isEqualTo("1000000")
        assertThat(cmd.args[1].flag).isEqualTo("--throughput")
    }

    @Test
    fun `parses multiple commands each with independent args`() {
        val config =
            parse(
                """
                name: kafka
                commands:
                  producer-perf:
                    args:
                      - flag: --num-records
                        variable: NUM_RECORDS
                        type: int
                        default: "1000000"
                  consumer-perf:
                    args:
                      - flag: --group
                        variable: GROUP
                        type: string
                        default: "bench"
                """.trimIndent(),
            )
        assertThat(config.commands).hasSize(2)
        assertThat(
            config.commands
                .getValue("producer-perf")
                .args[0]
                .flag,
        ).isEqualTo("--num-records")
        assertThat(
            config.commands
                .getValue("consumer-perf")
                .args[0]
                .flag,
        ).isEqualTo("--group")
    }

    @Test
    fun `command spec description defaults to empty string`() {
        val config =
            parse(
                """
                name: mydb
                commands:
                  start:
                    args:
                      - flag: --threads
                        variable: THREADS
                        type: int
                        default: "4"
                """.trimIndent(),
            )
        assertThat(config.commands.getValue("start").description).isEmpty()
    }

    @Test
    fun `command spec args default to empty list`() {
        val config =
            parse(
                """
                name: mydb
                commands:
                  start:
                    description: "Start the workload"
                """.trimIndent(),
            )
        assertThat(config.commands.getValue("start").args).isEmpty()
    }

    @Test
    fun `kit-ref arg parses alongside other arg types`() {
        val config =
            parse(
                """
                name: sysbench
                args:
                  - flag: --target
                    variable: TARGET
                    type: kit-ref
                  - flag: --threads
                    variable: THREADS
                    type: int
                  - flag: --workload
                    variable: WORKLOAD
                    type: string
                """.trimIndent(),
            )
        assertThat(config.args.map { it.type }).containsExactly(
            KitArgSpec.ArgType.KIT_REF,
            KitArgSpec.ArgType.INT,
            KitArgSpec.ArgType.STRING,
        )
    }

    /** The kit runner lays cluster-state variables over command args, so a clash would drop the arg's value. */
    @Nested
    inner class ReservedCommandArgNames {
        @ParameterizedTest
        @ValueSource(strings = ["CLUSTER_NAME", "DB_NODE_IPS", "KUBECONFIG", "BACKUP_NAME", "TENANT"])
        fun `a command arg named like a cluster variable is rejected, naming the arg and the variable`(variable: String) {
            assertThatThrownBy {
                parse(
                    """
                    name: mydb
                    commands:
                      start:
                        args:
                          - flag: --pick
                            variable: $variable
                    """.trimIndent(),
                )
            }.hasMessageContaining("--pick").hasMessageContaining(variable)
        }

        @Test
        fun `a command arg with an unreserved name loads`() {
            val config =
                parse(
                    """
                    name: mydb
                    commands:
                      start:
                        args:
                          - flag: --pick
                            variable: PICK
                    """.trimIndent(),
                )

            assertThat(
                config.commands
                    .getValue("start")
                    .args
                    .single()
                    .variable,
            ).isEqualTo("PICK")
        }
    }

    /**
     * A repeatable arg joins its values with a newline, and `resolved-args.env` stores one
     * `KEY=VALUE` per line, so only a string command arg may repeat.
     */
    @Nested
    inner class RepeatableArgs {
        @Test
        fun `a repeatable string command arg loads`() {
            val config =
                parse(
                    """
                    name: mydb
                    commands:
                      start:
                        args:
                          - flag: --env
                            variable: EXTRA_ENV
                            repeatable: true
                    """.trimIndent(),
                )

            assertThat(
                config.commands
                    .getValue("start")
                    .args
                    .single()
                    .repeatable,
            ).isTrue()
        }

        @Test
        fun `a repeatable top-level install arg is rejected, naming the arg`() {
            assertThatThrownBy {
                parse(
                    """
                    name: mydb
                    args:
                      - flag: --env
                        variable: EXTRA_ENV
                        repeatable: true
                    """.trimIndent(),
                )
            }.hasMessageContaining("--env")
        }

        @Test
        fun `a repeatable int or boolean arg is rejected, naming the arg`() {
            for (type in listOf("int", "boolean")) {
                assertThatThrownBy {
                    parse(
                        """
                        name: mydb
                        commands:
                          start:
                            args:
                              - flag: --count
                                variable: COUNT
                                type: $type
                                repeatable: true
                        """.trimIndent(),
                    )
                }.describedAs(type).hasMessageContaining("--count")
            }
        }
    }
}
