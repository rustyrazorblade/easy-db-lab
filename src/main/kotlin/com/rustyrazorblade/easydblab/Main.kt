package com.rustyrazorblade.easydblab

import com.github.ajalt.mordant.TermColors
import com.rustyrazorblade.easydblab.commands.profile.SetupProfileOptions
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.StartupInputs
import com.rustyrazorblade.easydblab.common.StartupProfile
import com.rustyrazorblade.easydblab.di.KoinModules
import com.rustyrazorblade.easydblab.services.CommandFailureReporter
import io.github.oshai.kotlinlogging.KotlinLoggingConfiguration
import org.koin.core.context.startKoin
import kotlin.system.exitProcess

fun main(arguments: Array<String>) {
    // Suppress kotlin-logging initialization message to prevent pollution of machine-readable output
    KotlinLoggingConfiguration.logStartupMessage = false

    // Resolve the profile once, before the graph is built over it: a name no source may use stops
    // the tool here, with one line naming the source and the remedy.
    val ready =
        when (val profile = SetupProfileOptions.startupProfile(arguments, StartupInputs.fromProcess())) {
            is StartupProfile.Ready -> profile
            is StartupProfile.Refused -> {
                with(TermColors()) { System.err.println(red(profile.message)) }
                exitProcess(Constants.ExitCodes.ERROR)
            }
        }

    // Initialize Koin dependency injection
    val koin =
        startKoin {
            modules(KoinModules.getAllModules(ready))
        }.koin

    // Build the event bus first: with EASY_DB_LAB_REDIS_URL set it pings Redis, and a Redis that
    // does not answer must stop the tool before any command runs, naming the variable and URL.
    when (val startup = StartupRedisCheck.resolveEventBus(koin)) {
        is StartupRedisCheck.Result.Ready -> Unit
        is StartupRedisCheck.Result.RedisUnavailable -> {
            with(TermColors()) { System.err.println(red(startup.message)) }
            exitProcess(Constants.ExitCodes.ERROR)
        }
    }

    val reporter = koin.get<CommandFailureReporter>()
    val parser = ParserStartup.buildOrReport(reporter) { CommandLineParser() } ?: exitProcess(Constants.ExitCodes.ERROR)
    parser.eval(arguments)
}
