package com.rustyrazorblade.easydblab.services

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.time.Duration

/**
 * How [BackendCall] classifies a backend read: each answer or socket failure, through GET and
 * POST alike, becomes the one [BackendReadException] it means, naming the backend and the read;
 * an interrupted read is thrown, not returned; and a body `parse` accepts is the result.
 */
class BackendCallTest {
    @AfterEach
    fun clearInterrupt() {
        Thread.interrupted()
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource("outcomes")
    fun `each answer or socket failure is the backend read failure it means`(
        method: String,
        http: RecordingObservabilityHttp,
        expected: Expected,
    ) {
        val failure = read(BackendCall(http, BACKEND, WHAT, PORT, ::connectMessage), method).exceptionOrNull()

        assertThat(failure).isInstanceOf(expected.type)
        failure as BackendReadException
        assertThat(failure.backend).isEqualTo(BACKEND)
        assertThat(failure.what).isEqualTo(WHAT)
        when (failure) {
            is BackendReadException.BackendError -> {
                assertThat(failure.status).isEqualTo(expected.status)
                assertThat(failure.firstLine).isEqualTo(expected.text)
                assertThat(failure.query).isEqualTo(REQUEST)
            }
            is BackendReadException.BadResponse -> {
                assertThat(failure.status).isEqualTo(expected.status)
                assertThat(failure.firstLine).isEqualTo(expected.text)
            }
            is BackendReadException.TimedOut, is BackendReadException.Unreachable ->
                assertThat(failure.cause?.let { it::class.java }).isEqualTo(expected.cause)
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("methods")
    fun `an interrupted read is thrown with the interrupt flag set, not returned`(method: String) {
        val http = RecordingObservabilityHttp(failure = InterruptedIOException("interrupted"))

        assertThatThrownBy { read(BackendCall(http, BACKEND, WHAT, PORT), method) }.isInstanceOf(InterruptedIOException::class.java)
        assertThat(Thread.currentThread().isInterrupted).isTrue()
    }

    @Test
    fun `a body parse accepts is the result, read from the port and path asked with the timeout asked`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, "7"), ObservabilityResponse(204, "8"))
        val call = BackendCall(http, BACKEND, WHAT, PORT)

        val got = call.get(PATH, TIMEOUT, REQUEST) { it.toInt() }
        val posted = call.post(PATH, "{\"q\":1}", TIMEOUT, REQUEST) { it.toInt() }

        assertThat(got.getOrNull()).isEqualTo(7)
        assertThat(posted.getOrNull()).isEqualTo(8)
        assertThat(http.calls).containsExactly(
            RecordingObservabilityHttp.Call("GET", PORT, PATH, "", TIMEOUT),
            RecordingObservabilityHttp.Call("POST", PORT, PATH, "{\"q\":1}", TIMEOUT),
        )
    }

    /** What a failed read must be: its type, and the status, text or cause it carries. */
    data class Expected(
        val type: Class<out BackendReadException>,
        val status: Int? = null,
        val text: String? = null,
        val cause: Class<out Throwable>? = null,
    )

    private fun read(
        call: BackendCall,
        method: String,
    ): Result<Int> =
        when (method) {
            "GET" -> call.get(PATH, TIMEOUT, REQUEST) { it.trim().toInt() }
            else -> call.post(PATH, "{}", TIMEOUT, REQUEST) { it.trim().toInt() }
        }

    private companion object {
        const val BACKEND = "Pyroscope"
        const val WHAT = "series read"
        const val PORT = 4040
        const val PATH = "/querier.v1.QuerierService/Series"
        const val REQUEST = "{service_name=\"cassandra\"}"
        val TIMEOUT: Duration = Duration.ofSeconds(7)

        /** Connect's error body, `{"code":"...","message":"..."}`: its message, or null for any other body. */
        fun connectMessage(body: String): String? =
            runCatching {
                Json
                    .parseToJsonElement(body)
                    .jsonObject["message"]
                    ?.jsonPrimitive
                    ?.content
            }.getOrNull()

        @JvmStatic
        fun methods(): List<String> = listOf("GET", "POST")

        @JvmStatic
        fun outcomes(): List<Arguments> =
            methods().flatMap { method ->
                cases().map { (http, expected) -> Arguments.of(method, http(), expected) }
            }

        fun cases(): List<Pair<() -> RecordingObservabilityHttp, Expected>> =
            listOf(
                { answering(504, "upstream timed out") } to Expected(BackendReadException.TimedOut::class.java),
                { RecordingObservabilityHttp(failure = SocketTimeoutException("read timed out")) } to
                    Expected(BackendReadException.TimedOut::class.java, cause = SocketTimeoutException::class.java),
                { RecordingObservabilityHttp(failure = ConnectException("Connection refused")) } to
                    Expected(BackendReadException.Unreachable::class.java, cause = ConnectException::class.java),
                { answering(400, "{\"code\":\"invalid_argument\",\"message\":\"parse error: bad selector\"}") } to
                    Expected(BackendReadException.BackendError::class.java, 400, "parse error: bad selector"),
                { answering(502, "<html>bad gateway</html>\n<body>nginx</body>") } to
                    Expected(BackendReadException.BackendError::class.java, 502, "<html>bad gateway</html>"),
                { answering(500, "") } to Expected(BackendReadException.BackendError::class.java, 500, "(empty body)"),
                { answering(200, "not a number\nsecond line") } to
                    Expected(BackendReadException.BadResponse::class.java, 200, "not a number"),
            )

        fun answering(
            code: Int,
            body: String,
        ) = RecordingObservabilityHttp(ObservabilityResponse(code, body))
    }
}
