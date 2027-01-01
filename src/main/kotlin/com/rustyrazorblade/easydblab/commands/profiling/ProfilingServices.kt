package com.rustyrazorblade.easydblab.commands.profiling

import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.annotations.RequiresProxy
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.commands.TimeWindowOptions
import com.rustyrazorblade.easydblab.commands.profiling.json.ServicesJson
import com.rustyrazorblade.easydblab.commands.readout.BackendFailureText
import com.rustyrazorblade.easydblab.commands.readout.TerminalText
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.common.describeIn
import com.rustyrazorblade.easydblab.services.BackendReadException
import com.rustyrazorblade.easydblab.services.ProfileCriteria
import com.rustyrazorblade.easydblab.services.ProfileQueryService
import org.koin.core.component.inject
import picocli.CommandLine.Command
import picocli.CommandLine.Mixin
import picocli.CommandLine.Option
import java.time.Clock
import java.time.ZoneId

/**
 * Lists the services of this cluster that sent profiles in a window, with their hosts, profilers
 * and short profile types, read from Pyroscope's query API through [ProfileQueryService]. It is a
 * discovery list, so it prints every row and has no `--limit`, and it shows no sample volume. A
 * read-only display command: it prints with `println` and emits no event; a backend failure is
 * printed and exits non-zero, and an empty window prints the sources of profiles and exits 0.
 *
 * Examples:
 * ```
 * easy-db-lab profiling services
 * easy-db-lab profiling services --host db0 --since 6h --json
 * ```
 */
@RequireProfileSetup
@RequiresProxy
@Command(
    name = "services",
    description = ["List the services that sent profiles, with their hosts, profilers and types"],
)
class ProfilingServices : PicoBaseCommand() {
    private val profiles: ProfileQueryService by inject()
    private val clock: Clock by inject()
    private val zone: ZoneId by inject()

    @Option(names = ["--host"], description = ["Only services that sent profiles from this host"])
    var host: String? = null

    @Option(names = ["--json"], description = ["Print the profiling.services.v1 JSON, with every host and native type"])
    var json: Boolean = false

    @Mixin
    var window = TimeWindowOptions()

    override fun execute() {
        requireLocalTelemetryStack("profiling services")
        val servicesWindow = readingTime { window.resolve(clock, zone) }

        val series =
            profiles
                .series(
                    ProfileCriteria.Filter(cluster = clusterState.clusterLabelName(), host = host),
                    servicesWindow,
                    Constants.ProfilingQuery.READ_TIMEOUT,
                ).getOrElse { failWith(failureText(it, servicesWindow), it) }
        val services = ServiceProfiles.of(series)

        println(
            if (json) {
                ServicesJson.of(servicesWindow, services).encode()
            } else {
                ProfilingServicesReport(servicesWindow, zone, host).render(services)
            },
        )
    }

    private fun failureText(
        failure: Throwable,
        failedWindow: TimeWindow,
    ): String =
        when (failure) {
            is BackendReadException -> BackendFailureText.of(failure, failedWindow, zone, SERVICE_LIST, ADVICE)
            else ->
                "Profile $SERVICE_LIST of ${failedWindow.describeIn(zone)} failed: " +
                    TerminalText.printable(failure.message ?: failure::class.simpleName.orEmpty())
        }

    private companion object {
        const val SERVICE_LIST = "service list"
        const val ADVICE = "Try a shorter --since, or --host."
    }
}
