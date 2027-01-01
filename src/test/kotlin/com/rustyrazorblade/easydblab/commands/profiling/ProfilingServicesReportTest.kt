package com.rustyrazorblade.easydblab.commands.profiling

import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.services.ProfileKind
import com.rustyrazorblade.easydblab.services.ProfileSeries
import com.rustyrazorblade.easydblab.services.Profiler
import com.rustyrazorblade.easydblab.services.profilereads.pyroscope.PyroscopeTypes
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.time.Instant
import java.time.ZoneOffset
import kotlin.random.Random

/**
 * How `profiling services` folds label sets into rows ([ServiceProfiles]) and prints them
 * ([ProfilingServicesReport]): the order of rows, hosts, profilers and types, the host cap, and
 * that every row prints.
 */
class ProfilingServicesReportTest {
    private val window = TimeWindow(Instant.parse("2026-12-19T17:00:00Z"), Instant.parse("2026-12-19T18:00:00Z"))

    private fun set(
        service: String?,
        host: String? = null,
        profiler: Profiler? = Profiler.EBPF,
        type: String = PyroscopeTypes.CPU,
    ) = ProfileSeries(service, host, profiler, PyroscopeTypes.kindOf(type), type)

    private fun render(
        series: List<ProfileSeries>,
        host: String? = null,
    ): String = ProfilingServicesReport(window, ZoneOffset.UTC, host).render(ServiceProfiles.of(series))

    @Test
    fun `rows are sorted by name and unknown_service is a plain row`() {
        val rows = ServiceProfiles.of(listOf(set("trino"), set("unknown_service"), set("cassandra"), set("trino", "app0")))

        assertThat(rows.map { it.service }).containsExactly("cassandra", "trino", "unknown_service")
    }

    @Test
    fun `sets with no service sort after the named rows and print a dash`() {
        val series = listOf(set("trino", "db1"), set(null, "db2"), set("cassandra", "db3"))

        assertThat(ServiceProfiles.of(series).map { it.service }).containsExactly("cassandra", "trino", null)
        assertThat(render(series).lines().last().split(WHITESPACE)).containsExactly("-", "db2", "ebpf", "cpu")
    }

    @Test
    fun `a row whose type IDs all map to no kind prints TYPES as a dash`() {
        val series = listOf(set("cassandra", "db1", type = "mutex:contentions:count:mutex:count"))

        assertThat(render(series).lines().last().split(WHITESPACE)).containsExactly("cassandra", "db1", "ebpf", "-")
    }

    @Test
    fun `every input set lands in exactly one row, for any order of the input`() {
        val random = Random(SEED)
        val series =
            (0 until 200).map {
                set(
                    service = "svc${random.nextInt(12)}",
                    host = "db${random.nextInt(30)}",
                    profiler = listOf(Profiler.EBPF, Profiler.ASPROF, null).random(random),
                    type = TYPES.random(random),
                )
            }

        val rows = ServiceProfiles.of(series)

        assertThat(ServiceProfiles.of(series.shuffled(random))).isEqualTo(rows)
        assertThat(rows.map { it.service }).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(series.map { it.service }.toSet())
        rows.forEach { row ->
            val own = series.filter { it.service == row.service }
            assertThat(row.hosts).containsExactlyInAnyOrderElementsOf(own.mapNotNull { it.host }.toSet())
            assertThat(row.nativeTypes).containsExactlyInAnyOrderElementsOf(own.map { it.nativeType }.toSet())
        }
    }

    @Test
    fun `hosts are in natural order, for any shuffle of them`() {
        val natural = listOf("app1", "db1", "db2", "db9", "db10", "db11", "db100")

        repeat(20) { round ->
            val series = natural.shuffled(Random(SEED + round)).map { set("cassandra", it) }
            assertThat(ServiceProfiles.of(series).single().hosts).containsExactlyElementsOf(natural)
        }
    }

    @ParameterizedTest
    @CsvSource(
        "2, 'db0,db1'",
        "5, 'db0,db1,db2,db3,db4'",
        "6, 'db0,db1,db2,db3,db4,+1'",
        "12, 'db0,db1,db2,db3,db4,+7'",
    )
    fun `HOSTS shows at most five, then how many more`(
        count: Int,
        expected: String,
    ) {
        val printed = render((0 until count).map { set("cassandra", "db$it") })

        assertThat(printed.lines().last()).isEqualTo("cassandra  $expected  ebpf       cpu")
    }

    @Test
    fun `a service with no host label prints a dash`() {
        assertThat(render(listOf(set("cassandra"))).lines().last()).isEqualTo("cassandra  -      ebpf       cpu")
    }

    @Test
    fun `PROFILERS lists asprof, ebpf, other values as written, then unknown`() {
        val series =
            listOf(
                set("cassandra", profiler = null),
                set("cassandra", profiler = Profiler("zeta")),
                set("cassandra", profiler = Profiler.EBPF),
                set("cassandra", profiler = Profiler("alpha")),
                set("cassandra", profiler = Profiler.ASPROF),
            )

        assertThat(ServiceProfiles.of(series).single().profilers).containsExactly("asprof", "ebpf", "alpha", "zeta", "unknown")
    }

    @Test
    fun `a stored unknown profiler and an unlabelled set print unknown once`() {
        val series = listOf(set("cassandra", profiler = Profiler("unknown")), set("cassandra", profiler = null))

        assertThat(ServiceProfiles.of(series).single().profilers).containsExactly("unknown")
    }

    @Test
    fun `TYPES lists the short names in kind order and no unmapped ID, which the JSON keeps`() {
        val series =
            listOf(PyroscopeTypes.WALL, "mutex:contentions:count:mutex:count", PyroscopeTypes.PARK_DELAY, PyroscopeTypes.CPU)
                .map { set("cassandra", type = it) }

        val row = ServiceProfiles.of(series).single()

        assertThat(row.kinds).containsExactly(ProfileKind.CPU, ProfileKind.LOCK, ProfileKind.WALL)
        assertThat(row.nativeTypes).hasSize(4).contains("mutex:contentions:count:mutex:count")
        assertThat(render(series).lines().last()).endsWith("cpu,lock,wall")
    }

    @Test
    fun `sixty services all print, under a header with the window, the host and the count`() {
        val series = (0 until 60).map { set("svc%02d".format(it), "db1") }

        val printed = render(series, host = "db1").lines()

        assertThat(printed.first())
            .isEqualTo("60 services sent profiles from host db1 between 2026-12-19T17:00:00Z and 2026-12-19T18:00:00Z.")
        assertThat(printed.drop(3)).hasSize(60)
        assertThat(printed.last()).startsWith("svc59")
    }

    @Test
    fun `no service prints the window and the sources of profiles`() {
        assertThat(render(emptyList())).isEqualTo(
            "No service sent profiles between 2026-12-19T17:00:00Z and 2026-12-19T18:00:00Z.\n${ProfilingSourcesText.TEXT}",
        )
    }

    @Test
    fun `a control character a sender wrote prints escaped`() {
        assertThat(render(listOf(set("bad\u001bname", "db\u00071"))).lines().last()).startsWith("bad\\u001bname  db\\u00071")
    }

    private companion object {
        const val SEED = 1379
        val WHITESPACE = Regex("\\s+")
        val TYPES =
            listOf(
                PyroscopeTypes.CPU,
                PyroscopeTypes.WALL,
                PyroscopeTypes.ALLOC_IN_NEW_TLAB,
                PyroscopeTypes.MONITOR_DELAY,
                "memory:alloc_in_new_tlab_objects:count:space:bytes",
            )
    }
}
