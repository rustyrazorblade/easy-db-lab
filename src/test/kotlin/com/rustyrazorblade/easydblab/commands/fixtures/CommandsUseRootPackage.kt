package com.rustyrazorblade.easydblab.commands.fixtures

import com.rustyrazorblade.easydblab.Context
import com.rustyrazorblade.easydblab.ContextFactory

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * in `commands` that names a root-package type other than `Context`. It sits under `commands` so the
 * root-package rule applies to it; the test imports it alone to prove the rule fails on it.
 */
class CommandsUseRootPackage(
    private val context: Context,
    private val factory: ContextFactory,
) {
    /** Keeps both the allowed `Context` and the forbidden `ContextFactory` in the class file. */
    fun describe(): String = "$context $factory"
}
