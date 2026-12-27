package com.rustyrazorblade.easydblab

import com.github.ajalt.mordant.TermColors
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.StartupInputs
import com.rustyrazorblade.easydblab.common.StartupProfile
import io.github.oshai.kotlinlogging.KotlinLoggingConfiguration
import kotlin.system.exitProcess

fun main(arguments: Array<String>) {
    // Suppress kotlin-logging initialization message to prevent pollution of machine-readable output
    KotlinLoggingConfiguration.logStartupMessage = false

    // Resolve the startup profile before the graph is built over it: a name no source may use stops
    // the tool here, with one line naming the source and the remedy. `profile setup --name` replaces
    // it after the parse, for one more run (`CliRun`).
    val ready =
        when (val profile = StartupProfile.resolve(StartupInputs.fromProcess())) {
            is StartupProfile.Ready -> profile
            is StartupProfile.Refused -> {
                with(TermColors()) { System.err.println(red(profile.message)) }
                exitProcess(Constants.ExitCodes.ERROR)
            }
        }

    // Both runs report a broken kit file once between them.
    val reportedKitFailures = mutableSetOf<String>()
    CliRun.run(ready) { CliRun.runOnce(arguments, it, reportedKitFailures) }
}
