package com.rustyrazorblade.easydblab.services.profilereads.pyroscope

import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.BackendReadException
import com.rustyrazorblade.easydblab.services.ObservabilityResponse
import com.rustyrazorblade.easydblab.services.ProfileCriteria
import com.rustyrazorblade.easydblab.services.ProfileKind
import com.rustyrazorblade.easydblab.services.ProfileSeries
import com.rustyrazorblade.easydblab.services.Profiler
import com.rustyrazorblade.easydblab.services.RecordingObservabilityHttp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.net.ConnectException
import java.time.Duration
import java.time.Instant

/** The `Series` request [PyroscopeProfileQueryService] sends, and how it reads Pyroscope's answers. */
class PyroscopeProfileQueryServiceTest {
    private val window =
        TimeWindow(Instant.parse("2026-12-19T17:04:05.750400Z"), Instant.parse("2026-12-19T17:14:05.250100Z"))
    private val filter = ProfileCriteria.Filter(cluster = "lab-1")
    private val timeout = Duration.ofSeconds(42)

    private fun series(
        http: RecordingObservabilityHttp,
        criteria: ProfileCriteria.Filter = filter,
    ): Result<List<ProfileSeries>> = PyroscopeProfileQueryService(http).series(criteria, window, timeout)

    private fun sentBody(http: RecordingObservabilityHttp) = Json.parseToJsonElement(http.calls.single().body).jsonObject

    @Test
    fun `the read is one Series POST to port 4040 with the caller's timeout`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, "{}"))

        series(http).getOrThrow()

        val call = http.calls.single()
        assertThat(call.method).isEqualTo("POST")
        assertThat(call.port).isEqualTo(4040)
        assertThat(call.path).isEqualTo("/querier.v1.QuerierService/Series")
        assertThat(call.timeout).isEqualTo(timeout)
    }

    @Test
    fun `the body holds the selector, the four label names, and the window in milliseconds covering it`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, "{}"))

        series(http, ProfileCriteria.Filter(cluster = "lab-1", host = "db1")).getOrThrow()

        val body = sentBody(http)
        assertThat(body.getValue("matchers").jsonArray.map { it.jsonPrimitive.content })
            .containsExactly("""{cluster="lab-1", hostname="db1"}""")
        assertThat(body.getValue("labelNames").jsonArray.map { it.jsonPrimitive.content })
            .containsExactly("service_name", "hostname", "profiler", "__profile_type__")
        assertThat(body.getValue("start").jsonPrimitive.long).isEqualTo(Instant.parse("2026-12-19T17:04:05.750Z").toEpochMilli())
        assertThat(body.getValue("end").jsonPrimitive.long).isEqualTo(Instant.parse("2026-12-19T17:14:05.251Z").toEpochMilli())
    }

    @Test
    fun `a window on whole milliseconds is sent unchanged`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, "{}"))
        val exact = TimeWindow(Instant.ofEpochMilli(1_000), Instant.ofEpochMilli(2_000))

        PyroscopeProfileQueryService(http).series(filter, exact, timeout).getOrThrow()

        assertThat(sentBody(http).getValue("start").jsonPrimitive.long).isEqualTo(1_000)
        assertThat(sentBody(http).getValue("end").jsonPrimitive.long).isEqualTo(2_000)
    }

    @Test
    fun `each label set becomes one series, with a missing label as null and the type mapped`() {
        // The shape task 1.1 recorded from Pyroscope 2.3.1, with the Java agent's wall ID and an unmapped count sibling.
        val answer =
            """
            {"labelsSet":[
              {"labels":[{"name":"__profile_type__","value":"process_cpu:cpu:nanoseconds:cpu:nanoseconds"},
                         {"name":"hostname","value":"db1"},{"name":"profiler","value":"asprof"},{"name":"service_name","value":"svc"}]},
              {"labels":[{"name":"__profile_type__","value":"wall:wall:nanoseconds:wall:nanoseconds"},
                         {"name":"hostname","value":"db2"},{"name":"service_name","value":"svc2"}]},
              {"labels":[{"name":"__profile_type__","value":"mutex:contentions:count:mutex:count"},
                         {"name":"service_name","value":"svc3"}]}]}
            """.trimIndent()
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, answer))

        assertThat(series(http).getOrThrow()).containsExactly(
            ProfileSeries("svc", "db1", Profiler.ASPROF, ProfileKind.CPU, "process_cpu:cpu:nanoseconds:cpu:nanoseconds"),
            ProfileSeries("svc2", "db2", null, ProfileKind.WALL, "wall:wall:nanoseconds:wall:nanoseconds"),
            ProfileSeries("svc3", null, null, null, "mutex:contentions:count:mutex:count"),
        )
    }

    @Test
    fun `an empty answer is an empty object, and reads as no series`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, "{}"))

        assertThat(series(http).getOrThrow()).isEmpty()
    }

    @Test
    fun `a refused selector fails with Connect's message and the selector sent`() {
        val refusal =
            """{"code":"invalid_argument","message":"failed to parse label selector \"{cluster=a\": 1:10: parse error"}"""
        val http = RecordingObservabilityHttp(ObservabilityResponse(400, refusal))

        val failure = series(http).exceptionOrNull()

        assertThat(failure).isInstanceOfSatisfying(BackendReadException.BackendError::class.java) {
            assertThat(it.backend).isEqualTo("Pyroscope")
            assertThat(it.status).isEqualTo(400)
            assertThat(it.firstLine).isEqualTo("""failed to parse label selector "{cluster=a": 1:10: parse error""")
            assertThat(it.query).isEqualTo("""{cluster="lab-1"}""")
        }
    }

    @Test
    fun `a 504 with Connect's deadline body is a timeout`() {
        // The body task 1.1 recorded for a query-backend timeout.
        val body =
            """{"code":"deadline_exceeded","message":"request timed out, decrease the duration of the request or add more label matchers"}"""
        val http = RecordingObservabilityHttp(ObservabilityResponse(504, body))

        assertThat(series(http).exceptionOrNull()).isInstanceOfSatisfying(BackendReadException.TimedOut::class.java) {
            assertThat(it.message).isEqualTo("Pyroscope query timed out")
            assertThat(it.query).isEqualTo(SELECTOR)
        }
    }

    @Test
    fun `a 200 that is not a Series answer is a bad response`() {
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, "<html>proxy</html>"))

        assertThat(series(http).exceptionOrNull()).isInstanceOfSatisfying(BackendReadException.BadResponse::class.java) {
            assertThat(it.query).isEqualTo(SELECTOR)
            assertThat(it.reason).isNotBlank()
        }
    }

    @Test
    fun `a label set with no profile type is a bad response that names Pyroscope and the missing label`() {
        val answer = """{"labelsSet":[{"labels":[{"name":"service_name","value":"svc"}]}]}"""
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, answer))

        assertThat(series(http).exceptionOrNull()).isInstanceOfSatisfying(BackendReadException.BadResponse::class.java) {
            assertThat(it.backend).isEqualTo("Pyroscope")
            assertThat(it.status).isEqualTo(200)
            assertThat(it.reason).contains("__profile_type__")
        }
    }

    @Test
    fun `an empty label value reads as absent`() {
        val answer =
            """
            {"labelsSet":[{"labels":[{"name":"__profile_type__","value":"process_cpu:cpu:nanoseconds:cpu:nanoseconds"},
              {"name":"hostname","value":""},{"name":"profiler","value":""},{"name":"service_name","value":"svc"}]}]}
            """.trimIndent()
        val http = RecordingObservabilityHttp(ObservabilityResponse(200, answer))

        assertThat(series(http).getOrThrow()).containsExactly(
            ProfileSeries("svc", null, null, ProfileKind.CPU, "process_cpu:cpu:nanoseconds:cpu:nanoseconds"),
        )
    }

    @Test
    fun `a refused connection is unreachable`() {
        val http = RecordingObservabilityHttp(failure = ConnectException("Connection refused"))

        assertThat(series(http).exceptionOrNull()).isInstanceOfSatisfying(BackendReadException.Unreachable::class.java) {
            assertThat(it.backend).isEqualTo("Pyroscope")
            assertThat(it.query).isEqualTo(SELECTOR)
        }
    }

    private companion object {
        /** The selector [filter] renders, which every failure names. */
        const val SELECTOR = """{cluster="lab-1"}"""
    }
}
