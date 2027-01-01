package com.rustyrazorblade.easydblab.services.command

/**
 * Ends the process with an exit code. A gate that must stop the CLI (profile setup done, Docker or
 * the SSH key missing) calls this instead of `exitProcess`, so a test can bind one that throws.
 *
 * Production binds `exitProcess`. A test binding must throw an [Error]: the executor turns every
 * [Exception] out of a gate into exit code 1.
 */
fun interface ProcessExit {
    /** Ends the process with [code]; never returns. */
    fun exit(code: Int): Nothing
}
