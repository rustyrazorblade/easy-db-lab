package com.rustyrazorblade.easydblab.commands.tracing

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestModules
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.captureStdout
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.services.BackendReadException
import com.rustyrazorblade.easydblab.services.FakeTraceQueryService
import com.rustyrazorblade.easydblab.services.TraceCriteria
import com.rustyrazorblade.easydblab.services.TraceOrder
import com.rustyrazorblade.easydblab.services.TraceQueryService
import com.rustyrazorblade.easydblab.services.TraceSearchRequest
import com.rustyrazorblade.easydblab.services.TraceSearchResult
import com.rustyrazorblade.easydblab.services.TraceSummary
import com.rustyrazorblade.easydblab.services.tracing.BucketQuery
import com.rustyrazorblade.easydblab.services.tracing.DurationFloor
import com.rustyrazorblade.easydblab.services.tracing.DurationSortSearch
import com.rustyrazorblade.easydblab.services.tracing.FakeSpanMetricsReader
import com.rustyrazorblade.easydblab.services.tracing.FloorStep
import com.rustyrazorblade.easydblab.services.tracing.SpanBuckets
import com.rustyrazorblade.easydblab.services.tracing.SpanMetricsReader
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.koin.core.module.Module
import org.koin.core.module.dsl.factoryOf
import org.koin.dsl.module
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import java.util.Random

/**
 * `tracing search --sort duration`: the floors [DurationFloor] picks from the span-duration
 * buckets, and the searches the command runs above them over fakes of Tempo and Mimir, with a
 * clock a test can move forward on each search, so the shared deadline is exact.
 *
 * The fixture histogram (milliseconds, cumulative) is `100: 1000, 400: 1150, 800: 1180,
 * 2000: 1200, +Inf: 1200`, so 200 spans lie above 100ms, 50 above 400ms, 20 above 800ms and none
 * above 2000ms. With the default `--limit 20` the floors are 800ms (20 spans) and 100ms (200).
 */
class DurationFloorTest : BaseKoinTest() {
    companion object {
        val NOW: Instant = TestModules.FIXED_CLOCK.instant()
        val MS100: Duration = Duration.ofMillis(100)
        val MS400: Duration = Duration.ofMillis(400)
        val MS800: Duration = Duration.ofMillis(800)
        val HISTOGRAM: SpanBuckets =
            SpanBuckets.of(listOf("100" to 1000.0, "400" to 1150.0, "800" to 1180.0, "2000" to 1200.0, "+Inf" to 1200.0))
        val TRACE_ID = Regex("^[0-9a-f]{32} ")
        private const val SAMPLE = Constants.Tracing.DURATION_SORT_SAMPLE
        private const val CASES = 500
        private const val BOUNDS = 12
        private const val MAX_BOUND_MS = 5000
        private const val SPANS = 400

        /** The default window, as the messages name it in the test zone. */
        private const val WINDOW_START = "2026-12-19T09:00:00-08:00"
        private const val WINDOW_END = "2026-12-19T10:00:00-08:00"

        /** A failure of the second search, and the text of the backend's own words it must still print. */
        @JvmStatic
        fun laterSearchFailures(): List<Arguments> =
            listOf(
                Arguments.of(
                    "backend error",
                    BackendReadException.BackendError("Tempo", "search", 500, "boom", "{ }"),
                    "failed with status 500: boom",
                ),
                Arguments.of(
                    "bad response",
                    BackendReadException.BadResponse("Tempo", "search", 200, "<html>", IllegalStateException("x")),
                    "a body that is not a search result: <html>",
                ),
                Arguments.of(
                    "unreachable",
                    BackendReadException.Unreachable("Tempo", "search", java.io.IOException("connection reset")),
                    "Could not reach Tempo for the search of $WINDOW_START to $WINDOW_END: connection reset",
                ),
            )

        /** One row per footer form: how many traces each searched floor returns, the footer, and the floors searched. */
        @JvmStatic
        fun footers(): List<Arguments> =
            listOf(
                Arguments.of("exact above the first floor", mapOf(MS800 to 143), "slowest 20 of 143 traces >= 800ms", listOf(MS800)),
                Arguments.of(
                    "a sample above the first floor",
                    mapOf(MS800 to SAMPLE),
                    "slowest 20 of a sample of 500 traces >= 800ms",
                    listOf(MS800),
                ),
                Arguments.of(
                    "exact above the second floor",
                    mapOf(MS800 to 3, MS100 to 30),
                    "slowest 20 of 30 traces >= 100ms",
                    listOf(MS800, MS100),
                ),
                Arguments.of(
                    "exact with no floor",
                    mapOf(MS800 to 1, MS100 to 2, null to 3),
                    "slowest 3 of 3; no floor",
                    listOf(MS800, MS100, null),
                ),
                Arguments.of(
                    "a sample with no floor, at the cap",
                    mapOf(MS800 to 1, MS100 to 2, null to SAMPLE),
                    "slowest 20 of a sample of 500 traces; no floor",
                    listOf(MS800, MS100, null),
                ),
            )
    }

    /** A clock that stands still until a test moves it. */
    private class SteppingClock(
        var now: Instant,
    ) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = now
    }

    private val clock = SteppingClock(NOW)
    private val tempo = FakeTraceQueryService()
    private val metrics = FakeSpanMetricsReader(buckets = Result.success(listOf(HISTOGRAM)))

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single<Clock> { clock }
                single<ZoneId> { TestModules.FIXED_ZONE }
                single<TraceQueryService> { tempo }
                single<SpanMetricsReader> { metrics }
                factoryOf(::DurationSortSearch)
            },
        )

    @BeforeEach
    fun seedCluster() {
        getKoin().get<ClusterStateManager>().replace(
            ClusterState(
                name = "test-cluster",
                clusterId = "c1",
                initConfig = InitConfig(target = AwsInitConfig()),
                target = TestProfiles.awsTarget(),
            ),
        )
    }

    private fun search(configure: TracingSearch.() -> Unit = {}): String =
        captureStdout {
            TracingSearch()
                .apply {
                    service = "svc"
                    sort = SearchSort.DURATION
                    configure()
                }.execute()
        }

    private fun failingSearch(configure: TracingSearch.() -> Unit): String =
        captureStdout {
            assertThatThrownBy {
                TracingSearch()
                    .apply {
                        service = "svc"
                        sort = SearchSort.DURATION
                        configure()
                    }.execute()
            }.isInstanceOf(CommandFailedException::class.java)
        }

    /** The trace ID of the [index]th trace [traces] builds, counting from 1. */
    private fun id(index: Int): String = String.format(Locale.ROOT, "%032x", index)

    /** [count] traces of distinct durations, fastest first, so the command must sort them. */
    private fun traces(count: Int): List<TraceSummary> =
        List(count) { index ->
            TraceSummary(
                traceId = id(index + 1),
                start = NOW.minusSeconds(60),
                rootService = "svc",
                rootOperation = "read",
                duration = Duration.ofMillis(1000L + index),
                spanCount = 1,
                errorSpanCount = 0,
                hosts = listOf("app0"),
                moreHosts = false,
            )
        }

    /** Answers each search by its `traceDuration` bound from [found], moving the clock [each] forward. */
    private fun answering(
        found: Map<Duration?, Int>,
        each: Duration = Duration.ZERO,
    ) {
        tempo.answer = { request ->
            clock.now = clock.now.plus(each)
            Result.success(TraceSearchResult(traces(found.getValue(request.minDuration())), inspectedBytes = 10))
        }
    }

    private fun rawQuery(command: TracingSearch) {
        command.service = null
        command.rawQuery = "{ }"
    }

    private fun TraceSearchRequest.minDuration(): Duration? = (criteria as TraceCriteria.Filter).minDuration

    private fun floorsSearched(): List<Duration?> = tempo.requests.map { it.minDuration() }

    private fun footerOf(output: String): String {
        val lines = output.lines()
        return lines[lines.indexOfFirst { it.startsWith("Open the first:") } - 1]
    }

    private fun rowIds(output: String): List<String> = output.lines().filter { TRACE_ID.containsMatchIn(it) }.map { it.take(32) }

    @Nested
    inner class Floors {
        private fun steps(
            limit: Int = 20,
            narrowed: Boolean = false,
            min: Duration? = null,
            max: Duration? = null,
            buckets: SpanBuckets? = HISTOGRAM,
        ) = DurationFloor.steps(buckets, limit, narrowed, min, max)

        @Test
        fun `step 1 is the highest lower bound with limit spans above it, step 2 the highest with ten times that`() {
            assertThat(steps()).containsExactly(FloorStep.Above(MS800), FloorStep.Above(MS100), FloorStep.NoFloor(null))
            assertThat(steps(limit = 5)).containsExactly(FloorStep.Above(MS800), FloorStep.Above(MS400), FloorStep.NoFloor(null))
        }

        @Test
        fun `errors or attributes need ten times the limit for step 1, so step 2 is the same and dropped`() {
            assertThat(steps(narrowed = true)).containsExactly(FloorStep.Above(MS100), FloorStep.NoFloor(null))
        }

        @Test
        fun `no bound above the maximum duration is a candidate`() {
            assertThat(steps(max = Duration.ofMillis(500))).containsExactly(
                FloorStep.Above(MS400),
                FloorStep.Above(MS100),
                FloorStep.NoFloor(null),
            )
        }

        @Test
        fun `a floor below the minimum duration searches at the minimum, and one at or below it adds nothing`() {
            val min = Duration.ofMillis(600)
            assertThat(steps(min = min)).containsExactly(FloorStep.Above(MS800), FloorStep.NoFloor(min))
            assertThat(steps(min = Duration.ofSeconds(1))).containsExactly(FloorStep.NoFloor(Duration.ofSeconds(1)))
        }

        @Test
        fun `no buckets, or too few spans for any floor, is step 3 alone`() {
            assertThat(steps(buckets = null)).containsExactly(FloorStep.NoFloor(null))
            assertThat(steps(limit = 300)).containsExactly(FloorStep.NoFloor(null))
        }

        /**
         * Over generated histograms and options: at most 3 steps; the last has no floor and keeps
         * the minimum; the floors fall strictly, are above the minimum, and each came from a bound
         * at or below the maximum (or is the minimum itself).
         */
        @Test
        fun `every generated histogram gives at most 3 falling floors that end with no floor`() {
            val seed = System.nanoTime()
            val random = Random(seed)
            repeat(CASES) {
                val bounds = (1..random.nextInt(BOUNDS)).map { random.nextInt(MAX_BOUND_MS) + 1 }.distinct().sorted()
                var cumulative = 0.0
                val samples =
                    bounds.map { bound ->
                        bound.toString() to
                            random
                                .nextInt(SPANS)
                                .toDouble()
                                .also { cumulative += it }
                                .let { cumulative }
                    }
                val buckets = SpanBuckets.of(samples + ("+Inf" to cumulative + random.nextInt(SPANS)))
                val min = Duration.ofMillis(random.nextInt(MAX_BOUND_MS).toLong()).takeIf { random.nextBoolean() }
                val max = Duration.ofMillis((min?.toMillis() ?: 0) + random.nextInt(MAX_BOUND_MS)).takeIf { random.nextBoolean() }
                val limit = random.nextInt(SPANS) + 1

                val steps = DurationFloor.steps(buckets, limit, random.nextBoolean(), min, max)

                val floors = steps.filterIsInstance<FloorStep.Above>().map { it.floor }
                val case = "seed $seed: bounds $bounds, min $min, max $max, limit $limit -> $steps"
                assertThat(steps).describedAs(case).hasSizeBetween(1, 3)
                assertThat(steps.last()).describedAs(case).isEqualTo(FloorStep.NoFloor(min))
                assertThat(floors).describedAs(case).isSortedAccordingTo(Comparator.reverseOrder()).doesNotHaveDuplicates()
                assertThat(floors).describedAs(case).allSatisfy { floor ->
                    assertThat(floor).isGreaterThan(min ?: Duration.ZERO)
                    if (max != null) assertThat(floor).isLessThanOrEqualTo(maxOf(max, min ?: Duration.ZERO))
                }
            }
        }
    }

    @Nested
    inner class Searches {
        @ParameterizedTest(name = "{0}")
        @MethodSource("com.rustyrazorblade.easydblab.commands.tracing.DurationFloorTest#footers")
        fun `each step stops at the first with limit traces and the footer says what it found`(
            case: String,
            found: Map<Duration?, Int>,
            footer: String,
            searched: List<Duration?>,
        ) {
            answering(found)

            val output = search()

            assertThat(footerOf(output)).describedAs(case).isEqualTo(footer)
            assertThat(floorsSearched()).describedAs(case).containsExactlyElementsOf(searched)
        }

        @Test
        fun `every search asks for the 500 sample with no order hint, and the rows are the slowest first`() {
            answering(mapOf(MS800 to 143))

            val output = search { limit = 5 }

            assertThat(tempo.requests).allSatisfy {
                assertThat(it.limit).isEqualTo(SAMPLE)
                assertThat(it.order).isEqualTo(TraceOrder.ANY)
            }
            assertThat(rowIds(output)).containsExactly(*(143 downTo 139).map(::id).toTypedArray())
        }

        @Test
        fun `the operation and host reach the bucket query, over at least the last minute`() {
            answering(mapOf(MS800 to 20))

            search {
                operation = "read"
                host = "app1"
                window.since = "30s"
            }

            assertThat(metrics.bucketReads).containsExactly(
                BucketQuery("test-cluster-c1", "svc", TimeWindow(NOW.minusSeconds(60), NOW), operation = "read", host = "app1"),
            )
        }

        @Test
        fun `errors need ten times the limit above the first floor`() {
            answering(mapOf(MS100 to 20))

            search { errors = true }

            assertThat(floorsSearched()).containsExactly(MS100)
        }

        @Test
        fun `the larger of the floor and the minimum duration is sent`() {
            answering(mapOf(MS800 to 1, Duration.ofMillis(600) to 2))

            search { minDuration = "600ms" }

            assertThat(floorsSearched()).containsExactly(MS800, Duration.ofMillis(600))
        }

        @Test
        fun `a maximum duration keeps every floor at or below it`() {
            answering(mapOf(MS400 to 20))

            search { maxDuration = "500ms" }

            assertThat(floorsSearched()).containsExactly(MS400)
            assertThat((tempo.requests.single().criteria as TraceCriteria.Filter).maxDuration).isEqualTo(Duration.ofMillis(500))
        }

        @Test
        fun `no buckets in the window searches with no floor at once`() {
            metrics.buckets = Result.success(emptyList())
            answering(mapOf(null to 3))

            assertThat(footerOf(search())).isEqualTo("slowest 3 of 3; no floor")
            assertThat(floorsSearched()).containsExactly(null)
        }

        @Test
        fun `at the deadline it prints what it found and how far it got`() {
            answering(mapOf(MS800 to 1, MS100 to 2), each = Duration.ofSeconds(70))

            val output = search()

            assertThat(tempo.requests.map { it.timeout }).containsExactly(Duration.ofSeconds(130), Duration.ofSeconds(60))
            assertThat(footerOf(output)).isEqualTo("stopped at the 130s search deadline after 2 searches at >= 100ms")
            assertThat(rowIds(output)).hasSize(2)
        }

        @Test
        fun `a search that times out after a finished one stops there`() {
            tempo.answer = { request ->
                when (request.minDuration()) {
                    MS800 -> Result.success(TraceSearchResult(traces(1), inspectedBytes = null))
                    else -> Result.failure(BackendReadException.TimedOut("Tempo", "search"))
                }
            }

            assertThat(footerOf(search())).isEqualTo("stopped at the 130s search deadline after 1 search at >= 800ms")
        }

        @Test
        fun `time left under a millisecond is no time left, so it stops and sends no sub-millisecond timeout`() {
            val almostAll = Constants.Tracing.SEARCH_TIMEOUT.minusNanos(500_000)
            answering(mapOf(MS800 to 1, MS100 to 2), each = almostAll)

            val output = search()

            assertThat(footerOf(output)).isEqualTo("stopped at the 130s search deadline after 1 search at >= 800ms")
            assertThat(floorsSearched()).containsExactly(MS800)
            assertThat(tempo.requests).allSatisfy { assertThat(it.timeout).isGreaterThanOrEqualTo(Duration.ofMillis(1)) }
        }

        @Test
        fun `a search that fails other than by timing out after a finished one fails the command`() {
            tempo.answer = { request ->
                when (request.minDuration()) {
                    MS800 -> Result.success(TraceSearchResult(traces(1), inspectedBytes = null))
                    else -> Result.failure(BackendReadException.BackendError("Tempo", "search", 500, "boom", "{ }"))
                }
            }

            val printed = failingSearch {}

            assertThat(printed).contains("Tempo search of").contains("failed with status 500: boom").doesNotContain("stopped")
        }

        @Test
        fun `the bytes read are the sum over every search, and unknown only when every search reports none`() {
            val sort = getKoin().get<DurationSortSearch>()
            val filter = TraceCriteria.Filter(cluster = "test-cluster-c1", service = "svc")
            val window = TimeWindow(NOW.minusSeconds(3600), NOW)

            fun bytesRead(
                each: Duration,
                found: Map<Duration?, Int>,
                bytes: Long?,
            ): Long? {
                tempo.answer = { request ->
                    clock.now = clock.now.plus(each)
                    Result.success(TraceSearchResult(traces(found.getValue(request.minDuration())), inspectedBytes = bytes))
                }
                return sort
                    .search(filter, window, 20)
                    .getOrThrow()
                    .result.inspectedBytes
            }

            assertThat(bytesRead(Duration.ZERO, mapOf(MS800 to 1, MS100 to 20), bytes = 10)).describedAs("two searches").isEqualTo(20)
            assertThat(bytesRead(Duration.ofSeconds(70), mapOf(MS800 to 1, MS100 to 2), bytes = 10)).describedAs("stopped").isEqualTo(20)
            assertThat(bytesRead(Duration.ZERO, mapOf(MS800 to 1, MS100 to 20), bytes = null)).describedAs("none reported").isNull()
        }

        @Test
        fun `a window that has not started reads no buckets, asks Tempo nothing and prints no footer`() {
            val output =
                search {
                    window.start = "now"
                    window.end = "+1h"
                }

            assertThat(output).contains("has not started yet")
            assertThat(output).doesNotContain("slowest").doesNotContain("stopped")
            assertThat(metrics.bucketReads).isEmpty()
            assertThat(tempo.requests).isEmpty()
        }

        @Test
        fun `a first search that fails is the command's failure`() {
            tempo.answer = { Result.failure(BackendReadException.TimedOut("Tempo", "search")) }

            assertThat(failingSearch {}).contains("Tempo did not finish the search")
        }

        @Test
        fun `a Mimir failure fails naming Mimir, and Tempo is not asked`() {
            metrics.buckets = Result.failure(BackendReadException.BackendError("Mimir", "search", 503, "overloaded", "sum(x)"))

            val printed = failingSearch {}

            assertThat(printed.trimEnd().lines()).containsExactly(
                "span-duration buckets unavailable: Mimir bucket read of $WINDOW_START to $WINDOW_END failed with status 503: overloaded",
                "Query: sum(x)",
            )
            assertThat(tempo.requests).isEmpty()
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("com.rustyrazorblade.easydblab.commands.tracing.DurationFloorTest#laterSearchFailures")
        fun `a later search that fails names its step and floor, keeps the backend's text and says the earlier result is discarded`(
            name: String,
            failure: Throwable,
            expectedText: String,
        ) {
            tempo.answer = { request ->
                when (request.minDuration()) {
                    MS800 -> Result.success(TraceSearchResult(traces(1), inspectedBytes = null))
                    else -> Result.failure(failure)
                }
            }

            val printed = failingSearch {}

            assertThat(printed.lines().first()).isEqualTo("search 2 of 3 (>= 100ms) failed; the result of search 1 is discarded.")
            assertThat(printed).contains(expectedText)
        }

        @Test
        fun `a limit above the sample is refused before anything is asked, and the sample itself is accepted`() {
            assertThat(failingSearch { limit = 501 }).contains("--limit 501 is above 500")
            assertThat(tempo.requests).isEmpty()
            assertThat(metrics.bucketReads).isEmpty()

            answering(mapOf(MS800 to 3, MS100 to 3, null to 3))
            search { limit = SAMPLE }
            assertThat(tempo.requests).isNotEmpty()
        }

        @Test
        fun `a raw query has no floor and one search, and says so`() {
            tempo.answer = { Result.success(TraceSearchResult(traces(SAMPLE), inspectedBytes = null)) }

            val sampled = search(::rawQuery)
            tempo.answer = { Result.success(TraceSearchResult(traces(3), inspectedBytes = null)) }
            val exact = search(::rawQuery)

            assertThat(footerOf(sampled)).isEqualTo("slowest 20 of a sample of 500; no floor with --query")
            assertThat(footerOf(exact)).isEqualTo("slowest 3 of 3; no floor with --query")
            assertThat(metrics.bucketReads).isEmpty()
            assertThat(tempo.requests.map { it.criteria }).containsOnly(TraceCriteria.Native("{ }"))
        }

        @Test
        fun `JSON prints the same rows with no footer`() {
            answering(mapOf(MS800 to 143))

            val json =
                Json
                    .parseToJsonElement(
                        search {
                            limit = 2
                            json = true
                        },
                    ).jsonObject

            assertThat(
                json.getValue("traces").jsonArray.map {
                    it.jsonObject
                        .getValue("traceId")
                        .jsonPrimitive.content
                },
            ).containsExactly(id(143), id(142))
            assertThat(json.keys).doesNotContain("footer")
        }

        @Test
        fun `nothing found prints the empty line and the service hint, with no footer`() {
            answering(mapOf(MS800 to 0, MS100 to 0, null to 0))

            val output = search()

            assertThat(output).contains("No traces matched between")
            assertThat(output).doesNotContain("slowest")
            assertThat(metrics.serviceReads).hasSize(1)
        }
    }
}
