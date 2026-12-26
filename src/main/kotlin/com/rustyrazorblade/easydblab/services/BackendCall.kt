package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.time.Duration

/**
 * The one classification of a read from an observability backend on the control node (Tempo,
 * Pyroscope), so every adapter reports the same failure the same way. Each adapter holds one, built
 * with its [backend] name, the read words [what] (`search`), the service's [port] and an
 * [errorMessage] reader, so no call repeats them.
 *
 * A read's outcome:
 * - a `SocketTimeoutException` or a 504 is [BackendReadException.TimedOut];
 * - another `InterruptedIOException` is the user stopping the command: it is not a result, so it
 *   propagates with the thread's interrupt flag set again;
 * - another `IOException` is [BackendReadException.Unreachable];
 * - another status outside 2xx is [BackendReadException.BackendError] with the request and
 *   [errorMessage]'s text, or the body's first line when it gives none;
 * - a 2xx body that `parse` refuses with an [IllegalArgumentException] is [BackendReadException.BadResponse].
 *
 * Any other failure (no control node, a bug in `parse`) is not the backend's and is thrown.
 *
 * @property errorMessage the backend's own error text in a failed response body, or null when the
 * body is not in the backend's error form.
 */
class BackendCall(
    private val http: ObservabilityHttp,
    private val backend: String,
    private val what: String,
    private val port: Int,
    private val errorMessage: (String) -> String? = { null },
) {
    private val failures = BackendReadFailures(backend, what)

    /** GETs [path] waiting [timeout], and reads a 2xx body with [parse]; [request] is what a failure names. */
    fun <T> get(
        path: String,
        timeout: Duration,
        request: String,
        parse: (String) -> T,
    ): Result<T> = exchange(request, parse) { http.get(port, path, timeout) }

    /** POSTs [body] as JSON to [path] waiting [timeout], and reads a 2xx body with [parse], as [get]. */
    fun <T> post(
        path: String,
        body: String,
        timeout: Duration,
        request: String,
        parse: (String) -> T,
    ): Result<T> = exchange(request, parse) { http.post(port, path, body, timeout = timeout) }

    private fun <T> exchange(
        request: String,
        parse: (String) -> T,
        send: () -> ObservabilityResponse,
    ): Result<T> {
        val response =
            try {
                send()
            } catch (e: IOException) {
                return Result.failure(failures.classify(e))
            }
        return read(response, request, parse)
    }

    private fun <T> read(
        response: ObservabilityResponse,
        request: String,
        parse: (String) -> T,
    ): Result<T> {
        val firstLine =
            response.body
                .lineSequence()
                .first()
                .ifBlank { Constants.Tracing.EMPTY_BODY }
        return when (response.code) {
            Constants.HttpStatus.GATEWAY_TIMEOUT -> Result.failure(BackendReadException.TimedOut(backend, what))
            in SUCCESS -> parsed(response, firstLine, parse)
            else -> {
                val text = errorMessage(response.body)?.takeIf { it.isNotBlank() } ?: firstLine
                Result.failure(BackendReadException.BackendError(backend, what, response.code, text, request))
            }
        }
    }

    private fun <T> parsed(
        response: ObservabilityResponse,
        firstLine: String,
        parse: (String) -> T,
    ): Result<T> =
        try {
            Result.success(parse(response.body))
        } catch (e: IllegalArgumentException) {
            Result.failure(BackendReadException.BadResponse(backend, what, response.code, firstLine, e))
        }

    private companion object {
        val SUCCESS = Constants.HttpStatus.OK until Constants.HttpStatus.MULTIPLE_CHOICES
    }
}

/**
 * The socket side of [BackendCall]'s classification, for a reader that sends its requests through
 * another client ([MimirQueryService]) and so holds no [BackendCall]: a timeout is
 * [BackendReadException.TimedOut], another interrupted read propagates with the interrupt flag set,
 * and a failed connection is [BackendReadException.Unreachable], each naming [backend] and [what].
 */
class BackendReadFailures(
    private val backend: String,
    private val what: String,
) {
    /** [failure] as the [BackendReadException] it means; a failure that is not a socket's passes through unchanged. */
    fun classify(failure: Throwable): Throwable =
        when (failure) {
            // SocketTimeoutException is an InterruptedIOException, so it must stay first.
            is SocketTimeoutException -> BackendReadException.TimedOut(backend, what, failure)
            is InterruptedIOException -> {
                Thread.currentThread().interrupt()
                throw failure
            }
            is IOException -> BackendReadException.Unreachable(backend, what, failure)
            else -> failure
        }
}
