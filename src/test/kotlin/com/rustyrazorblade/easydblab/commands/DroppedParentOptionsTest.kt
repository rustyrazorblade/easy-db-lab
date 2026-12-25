package com.rustyrazorblade.easydblab.commands

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.junit.jupiter.api.Test
import picocli.CommandLine
import picocli.CommandLine.Model.CommandSpec
import picocli.CommandLine.Model.OptionSpec

/**
 * Tests the rule that an option given to a command group ahead of one of its subcommands is
 * refused, on a synthetic picocli tree: `tool group [--kit] leaf [--size]`.
 */
class DroppedParentOptionsTest {
    private fun tree(): CommandLine {
        val leaf = CommandSpec.create().name("leaf").addOption(option("--size"))
        val group =
            CommandSpec
                .create()
                .name("group")
                .addOption(option("--kit"))
                .addOption(option("--from"))
        group.addSubcommand("leaf", CommandLine(leaf))
        val root = CommandLine(CommandSpec.create().name("tool"))
        root.addSubcommand("group", CommandLine(group))
        return root
    }

    private fun option(name: String): OptionSpec = OptionSpec.builder(name).type(String::class.java).build()

    @Test
    fun groupOptionBeforeSubcommandIsRefusedOnTheGroup() {
        val root = tree()
        val parsed = root.parseArgs("group", "--kit", "x", "--from", "y", "leaf")

        val refusal = catchThrowableOfType(CommandLine.ParameterException::class.java) { DroppedParentOptions.refuse(parsed) }

        assertThat(refusal.message).isEqualTo(
            "'tool group leaf' does not use --kit, --from: those options are given to 'tool group'. " +
                "Give each option after the command it belongs to.",
        )
        assertThat(refusal.commandLine.commandName).isEqualTo("group")
    }

    @Test
    fun optionsOnTheCommandThatRunsPass() {
        val parsed = tree().parseArgs("group", "leaf", "--size", "1")

        assertThatCode { DroppedParentOptions.refuse(parsed) }.doesNotThrowAnyException()
    }

    @Test
    fun groupOptionWithNoSubcommandPasses() {
        val parsed = tree().parseArgs("group", "--kit", "x")

        assertThatCode { DroppedParentOptions.refuse(parsed) }.doesNotThrowAnyException()
    }
}
