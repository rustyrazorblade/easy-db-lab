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
 * - another status but 200 is [BackendReadException.BackendError] with the request and
 *   [errorMessage]'s text, or the body's first line when it gives none;
 * - a 200 body that `parse` refuses with an [IllegalArgumentException] is [BackendReadException.BadResponse].
 *
 * A body's first line is printed at most [Constants.BackendRead.EXCERPT_CHARS] long. Any other
 * failure (no control node, a bug in `parse`) is not the backend's and is thrown.
 *
 * @property errorMessage the backend's own error text in a failed response body, or null when the
 * body is not in the backend's error form.
 * @property detailedFailures whether every failure names its request, and a refused body the parse
 * reason. The profiling reads set it; Tempo leaves it off, so the tracing commands print what they
 * always have.
 */
class BackendCall(
    private val http: ObservabilityHttp,
    private val backend: String,
    private val what: String,
    private val port: Int,
    private val errorMessage: (String) -> String? = { null },
    private val detailedFailures: Boolean = false,
) {
    private val failures = BackendReadFailures(backend, what)

    /** GETs [path] waiting [timeout], and reads a 200 body with [parse]; [request] is what a failure names. */
    fun <T> get(
        path: String,
        timeout: Duration,
        request: String,
        parse: (String) -> T,
    ): Result<T> = exchange(request, parse) { http.get(port, path, timeout) }

    /** POSTs [body] as JSON to [path] waiting [timeout], and reads a 200 body with [parse], as [get]. */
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
                return Result.failure(failures.classify(e, request.takeIf { detailedFailures }))
            }
        return read(response, request, parse)
    }

    private fun <T> read(
        response: ObservabilityResponse,
        request: String,
        parse: (String) -> T,
    ): Result<T> {
        val firstLine = excerpt(response.body)
        val named = request.takeIf { detailedFailures }
        return when (response.code) {
            Constants.HttpStatus.GATEWAY_TIMEOUT -> Result.failure(BackendReadException.TimedOut(backend, what, query = named))
            Constants.HttpStatus.OK -> parsed(response, firstLine, named, parse)
            else -> {
                val text = errorMessage(response.body)?.takeIf { it.isNotBlank() } ?: firstLine
                Result.failure(BackendReadException.BackendError(backend, what, response.code, text, request))
            }
        }
    }

    private fun <T> parsed(
        response: ObservabilityResponse,
        firstLine: String,
        named: String?,
        parse: (String) -> T,
    ): Result<T> =
        try {
            Result.success(parse(response.body))
        } catch (e: IllegalArgumentException) {
            val reason = if (detailedFailures) e.message ?: e::class.simpleName else null
            Result.failure(BackendReadException.BadResponse(backend, what, response.code, firstLine, e, named, reason))
        }

    /** The first line of [body], cut to [Constants.BackendRead.EXCERPT_CHARS], or the empty-body text. */
    private fun excerpt(body: String): String {
        val line = body.lineSequence().first()
        return when {
            line.isBlank() -> Constants.BackendRead.EMPTY_BODY
            line.length <= Constants.BackendRead.EXCERPT_CHARS -> line
            else -> "${line.take(Constants.BackendRead.EXCERPT_CHARS)}... (${line.length} characters)"
        }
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
    /**
     * [failure] as the [BackendReadException] it means, naming [query] when given; a failure that is
     * not a socket's passes through unchanged. It does not return for an interrupted read that is not
     * a timeout: it sets the thread's interrupt flag again and throws [failure], so the stop propagates.
     */
    fun classify(
        failure: Throwable,
        query: String? = null,
    ): Throwable =
        when (failure) {
            // SocketTimeoutException is an InterruptedIOException, so it must stay first.
            is SocketTimeoutException -> BackendReadException.TimedOut(backend, what, failure, query)
            is InterruptedIOException -> {
                Thread.currentThread().interrupt()
                throw failure
            }
            is IOException -> BackendReadException.Unreachable(backend, what, failure, query)
            else -> failure
        }
}
