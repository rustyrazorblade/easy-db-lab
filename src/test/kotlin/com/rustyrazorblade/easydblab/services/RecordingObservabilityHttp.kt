package com.rustyrazorblade.easydblab.services

import java.io.IOException
import java.time.Duration

/**
 * An [ObservabilityHttp] that records each request and answers from a queue, for testing the code
 * that builds requests and reads responses without a network. Unanswered requests get a 200 with an
 * empty body. Given a [failure], every request is recorded and then fails with it, as a socket does.
 */
class RecordingObservabilityHttp(
    vararg answers: ObservabilityResponse,
    private val failure: IOException? = null,
) : ObservabilityHttp {
    /** One recorded request. */
    data class Call(
        val method: String,
        val port: Int,
        val path: String,
        val body: String,
        val timeout: Duration,
    )

    private val pending = ArrayDeque(answers.toList())
    val calls = mutableListOf<Call>()

    override fun get(
        port: Int,
        pathAndQuery: String,
        timeout: Duration,
    ): ObservabilityResponse = answer(Call("GET", port, pathAndQuery, "", timeout))

    override fun post(
        port: Int,
        path: String,
        body: String,
        contentType: String,
        timeout: Duration,
    ): ObservabilityResponse = answer(Call("POST", port, path, body, timeout))

    private fun answer(call: Call): ObservabilityResponse {
        calls.add(call)
        failure?.let { throw it }
        return pending.removeFirstOrNull() ?: ObservabilityResponse(200, "")
    }
}
