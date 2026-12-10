package com.rustyrazorblade.easydblab.configuration.fixtures

import com.rustyrazorblade.easydblab.commands.PicoBaseCommand

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * in `configuration` that depends on the `commands` package. It sits under `configuration` so the
 * configuration-to-commands rule applies to it; the test imports it alone to prove the rule fails on it.
 */
class ConfigurationUsesCommands(
    val command: PicoBaseCommand,
)
