package com.rustyrazorblade.easydblab.services.command

/**
 * What the test graph's [ProcessExit] throws in place of ending the JVM. An [Error], so the
 * executor's failure handling, which turns any [Exception] into exit code 1, lets it out.
 *
 * It unwinds through every `finally` on the way out, which the real `exitProcess` never does, so a
 * test that sees it asserts nothing about cleanup.
 */
class ExitCalled(
    val code: Int,
) : Error("process exit $code")
