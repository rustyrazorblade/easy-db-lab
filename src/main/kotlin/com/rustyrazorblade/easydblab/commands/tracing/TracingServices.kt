package com.rustyrazorblade.easydblab.commands.tracing

import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.annotations.RequiresProxy
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.commands.TimeWindowOptions
import com.rustyrazorblade.easydblab.commands.tracing.json.ServicesJson
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.services.tracing.SpanMetricsReader
import org.koin.core.component.inject
import picocli.CommandLine.Command
import picocli.CommandLine.Mixin
import picocli.CommandLine.Option
import java.time.Clock
import java.time.ZoneId

/**
 * Lists the services of this cluster that sent spans in a window, with their span counts and
 * busiest operations. The counts come from the span metrics in Mimir, not from Tempo, so they are
 * spans sent, not requests. A read-only display command: it prints with `println` and emits no
 * event; a backend failure is printed and exits non-zero.
 *
 * Examples:
 * ```
 * easy-db-lab tracing services
 * easy-db-lab tracing services --since 6h --json
 * ```
 */
@RequireProfileSetup
@RequiresProxy
@Command(
    name = "services",
    description = ["List the services that sent spans, with their busiest operations"],
)
class TracingServices : PicoBaseCommand() {
    private val spanMetrics: SpanMetricsReader by inject()
    private val clock: Clock by inject()
    private val zone: ZoneId by inject()

    @Option(names = ["--limit", "-n"], description = ["Most services to list (default: 20)"])
    var limit: Int = Constants.Tracing.DEFAULT_LIMIT

    @Option(names = ["--json"], description = ["Print the tracing.services.v1 JSON, with every operation"])
    var json: Boolean = false

    @Mixin
    var window = TimeWindowOptions()

    override fun execute() {
        requireLocalTelemetryStack("tracing services")
        if (limit <= 0) failWith("--limit must be positive, not $limit.")
        val servicesWindow = readingTime { window.resolve(clock, zone) }

        val services =
            spanMetrics
                .services(clusterState.clusterLabelName(), servicesWindow)
                .getOrElse { failWith(TracingFailureText.of(it, servicesWindow, zone, SERVICE_LIST), it) }

        println(
            if (json) {
                ServicesJson.of(servicesWindow, services.take(limit)).encode()
            } else {
                ServicesReport(servicesWindow, zone, limit).render(services)
            },
        )
    }

    private companion object {
        const val SERVICE_LIST = "service list"
    }
}
