package com.rustyrazorblade.easydblab.commands.fixtures

import com.rustyrazorblade.easydblab.di.KoinModules

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * in `commands` that depends on the `di` package. It sits under `commands` so the commands-to-di rule
 * applies to it; the test imports it alone to prove the rule fails on it.
 */
class CommandsUseDi {
    /** Reads the `KoinModules` object, so the class file holds a real reference to it. */
    fun modules(): KoinModules = KoinModules
}
