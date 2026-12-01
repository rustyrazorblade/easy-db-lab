package com.rustyrazorblade.easydblab.commands.fixtures

import com.rustyrazorblade.easydblab.CommandLineParser

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * in `commands` that names a root-package type. It sits under `commands` so the root-package rule
 * applies to it; the test imports it alone to prove the rule fails on it.
 */
class CommandsUseRootPackage {
    /** A class literal puts a real reference to the root-package type in the class file. */
    fun parserType(): Class<CommandLineParser> = CommandLineParser::class.java
}
