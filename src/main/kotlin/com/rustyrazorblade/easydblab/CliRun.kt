package com.rustyrazorblade.easydblab

import com.github.ajalt.mordant.TermColors
import com.rustyrazorblade.easydblab.common.ActiveProfile
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.StartupProfile
import com.rustyrazorblade.easydblab.di.KoinModules
import com.rustyrazorblade.easydblab.services.CommandFailureReporter
import com.rustyrazorblade.easydblab.services.ProfileRestartRequest
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.module.Module
import kotlin.system.exitProcess

/**
 * One process's runs of the CLI: one, or two when `profile setup --name` names another profile.
 *
 * The Koin graph is built over one profile, and the parser tree is built from the graph, so setting
 * up another profile needs a new graph and a new parse. The command records the request in
 * [ProfileRestartRequest]; after the first run ends normally, the composition root stops that graph
 * and runs the whole CLI once more, with the named profile active. The second run parses the
 * arguments again with picocli; nothing reads them before a parse. It runs at most once: a request
 * from the second run is a defect.
 *
 * The first graph's Redis connection stays open until the process exits. Nothing reads it, and
 * closing it early would gain nothing.
 */
object CliRun {
    /** Runs [once] over [ready], and once more over the profile it requested, if any. */
    fun run(
        ready: StartupProfile.Ready,
        once: (StartupProfile.Ready) -> ActiveProfile?,
    ) {
        val requested = once(ready) ?: return
        val second = once(ready.copy(profile = requested))
        check(second == null) { "the run over '${requested.name}' requested another restart, over '${second?.name}'; this is a defect" }
    }

    /**
     * One whole CLI run over [ready]: the graph from [modules], the Redis check, the parser and the
     * command. It returns the profile a command asked the CLI to run over next, after stopping this
     * run's graph, or null when none did. A failed run exits the process. [reportedKitFailures] is
     * the caller's set of kit files whose load failure was already reported; both runs of one
     * process pass the same set, so a broken kit is reported once.
     */
    fun runOnce(
        arguments: Array<String>,
        ready: StartupProfile.Ready,
        reportedKitFailures: MutableSet<String>,
        modules: (StartupProfile.Ready) -> List<Module> = KoinModules::getAllModules,
    ): ActiveProfile? {
        val koin = startKoin { modules(modules(ready)) }.koin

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
        val parser =
            ParserStartup.buildOrReport(reporter) { CommandLineParser(reportedKitFailures) }
                ?: exitProcess(Constants.ExitCodes.ERROR)
        parser.eval(arguments)

        val requested = koin.get<ProfileRestartRequest>().requested ?: return null
        stopKoin()
        return requested
    }
}
