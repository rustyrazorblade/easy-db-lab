package com.rustyrazorblade.easydblab.commands.readout

import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.BackendReadException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset

/**
 * How [BackendFailureText] words each kind of backend read failure: every case names the backend,
 * the read, the window, and the status or the cause, whatever the backend, and escapes the text
 * the backend sent. A failure that names its request ends with `Query:`, and a refused body with
 * its parse reason; one that names neither prints as the tracing commands always have.
 */
class BackendFailureTextTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("failures")
    fun `each failure names the backend, the read, the window and the status or cause`(
        failure: BackendReadException,
        expected: String,
    ) {
        assertThat(BackendFailureText.of(failure, WINDOW, ZoneOffset.UTC, WHAT, ADVICE)).isEqualTo(expected)
    }

    private companion object {
        const val WHAT = "series read"
        const val ADVICE = "Try a shorter --since."
        const val SELECTOR = "{cluster=\"lab\"}"
        const val DESCRIBED = "2026-12-19T17:00:00Z to 2026-12-19T18:00:00Z"
        val WINDOW = TimeWindow(Instant.parse("2026-12-19T17:00:00Z"), Instant.parse("2026-12-19T18:00:00Z"))

        @JvmStatic
        fun failures(): List<Arguments> =
            listOf(
                Arguments.of(
                    BackendReadException.TimedOut("Pyroscope", "series"),
                    "Pyroscope did not finish the $WHAT of $DESCRIBED in time.\n$ADVICE",
                ),
                Arguments.of(
                    BackendReadException.BackendError(
                        "Pyroscope",
                        "series",
                        400,
                        "bad\u001b[2J selector",
                        "/querier.v1.QuerierService/Series",
                    ),
                    "Pyroscope $WHAT of $DESCRIBED failed with status 400: bad\\u001b[2J selector\n" +
                        "Query: /querier.v1.QuerierService/Series",
                ),
                Arguments.of(
                    BackendReadException.BadResponse("Pyroscope", "series", 200, "<html>", IllegalArgumentException("not JSON")),
                    "Pyroscope answered the $WHAT of $DESCRIBED with status 200 and a body that is not a $WHAT result: <html>",
                ),
                Arguments.of(
                    BackendReadException.Unreachable("Pyroscope", "series", IOException("Connection refused")),
                    "Could not reach Pyroscope for the $WHAT of $DESCRIBED: Connection refused",
                ),
                Arguments.of(
                    BackendReadException.TimedOut("Pyroscope", "series", query = SELECTOR),
                    "Pyroscope did not finish the $WHAT of $DESCRIBED in time.\n$ADVICE\nQuery: $SELECTOR",
                ),
                Arguments.of(
                    BackendReadException.Unreachable("Pyroscope", "series", IOException("Connection refused"), SELECTOR),
                    "Could not reach Pyroscope for the $WHAT of $DESCRIBED: Connection refused\nQuery: $SELECTOR",
                ),
                Arguments.of(
                    BackendReadException.BadResponse(
                        "Pyroscope",
                        "series",
                        200,
                        "{}",
                        IllegalArgumentException("no type"),
                        SELECTOR,
                        "a label set has no \u001b[2J type",
                    ),
                    "Pyroscope answered the $WHAT of $DESCRIBED with status 200 and a body that is not a $WHAT result: {}\n" +
                        "Reason: a label set has no \\u001b[2J type\nQuery: $SELECTOR",
                ),
            )
    }
}
