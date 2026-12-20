package com.rustyrazorblade.easydblab.commands.converters

import com.rustyrazorblade.easydblab.common.TimeParseException
import com.rustyrazorblade.easydblab.common.TimeParser
import picocli.CommandLine.ITypeConverter
import picocli.CommandLine.TypeConversionException
import java.time.Clock
import java.time.ZoneId

/**
 * PicoCLI converter that parses a human `--time` string to epoch milliseconds.
 *
 * The `grafana annotate` command places a marker on the Grafana timeline at a point in time. Grafana
 * annotations use epoch milliseconds. The grammar is the one every time option in the tool reads,
 * [TimeParser.parsePoint]: `now`, an offset such as `-1h30m` or `+30m`, an ISO-8601 instant, a
 * local date-time or time of day, or epoch milliseconds. An empty string is `now`.
 *
 * @param parser the parser, over the clock and zone the point is read against; the default is the
 *   system clock in the system zone, since picocli builds a converter with no arguments.
 */
class PicoEpochMillisConverter(
    private val parser: TimeParser = TimeParser(Clock.systemUTC(), ZoneId.systemDefault()),
) : ITypeConverter<Long> {
    override fun convert(value: String): Long =
        try {
            parser.parsePoint(value.ifBlank { "now" }).toEpochMilli()
        } catch (e: TimeParseException) {
            throw TypeConversionException(e.message ?: "Cannot parse time '$value'.").also { it.initCause(e) }
        }
}
