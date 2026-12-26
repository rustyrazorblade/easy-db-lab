package com.rustyrazorblade.easydblab.services

/**
 * Why a read from an observability backend (Tempo, Mimir, Pyroscope) failed. A command reports
 * [TimedOut] with advice to narrow the read, [BackendError] with the backend's own words and the
 * request it was sent, [BadResponse] with what came back, and [Unreachable] with the connection's
 * failure. Each names its [backend] and the read it was ([what], such as `search`), so the
 * command's text and the exception's message do too. One type serves every backend, so every
 * read-out command words a failure the same way.
 */
sealed class BackendReadException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    /** The name of the backend that failed, for the message the user reads. */
    abstract val backend: String

    /** The read that failed, in the words the message uses: `search`. */
    abstract val what: String

    /**
     * The request the read sent (a query or a path), when the failure names it. A [BackendError]
     * always does; the other cases do when the reader that built them chose to.
     */
    abstract val query: String?

    /**
     * [backend] answered [status] to [query], the request it was sent (a query or a path), with
     * [firstLine] the first line of its body.
     */
    class BackendError(
        override val backend: String,
        override val what: String,
        val status: Int,
        val firstLine: String,
        override val query: String,
    ) : BackendReadException("$backend $what failed with status $status: $firstLine")

    /**
     * [backend] answered [status] with a body that is not a [what] result; [firstLine] is its first
     * line, and [reason], when given, why the body was refused.
     */
    class BadResponse(
        override val backend: String,
        override val what: String,
        val status: Int,
        val firstLine: String,
        cause: Throwable,
        override val query: String? = null,
        val reason: String? = null,
    ) : BackendReadException("$backend answered status $status with a body that is not a $what result: $firstLine", cause)

    /** [backend] could not be reached, or the connection failed before it answered. */
    class Unreachable(
        override val backend: String,
        override val what: String,
        cause: Throwable,
        override val query: String? = null,
    ) : BackendReadException("Could not reach $backend: ${cause.message ?: cause::class.simpleName}", cause)

    /** [backend] did not finish the [what] in time, on its side or ours. */
    class TimedOut(
        override val backend: String,
        override val what: String,
        cause: Throwable? = null,
        override val query: String? = null,
    ) : BackendReadException("$backend $what timed out", cause)
}
