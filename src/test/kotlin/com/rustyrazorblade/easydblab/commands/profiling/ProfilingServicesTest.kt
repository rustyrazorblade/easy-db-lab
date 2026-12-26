package com.rustyrazorblade.easydblab.commands.profiling

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestModules
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.captureStdout
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TelemetryRedirect
import com.rustyrazorblade.easydblab.common.TimeWindow
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.services.BackendReadException
import com.rustyrazorblade.easydblab.services.FakeProfileQueryService
import com.rustyrazorblade.easydblab.services.ProfileCriteria
import com.rustyrazorblade.easydblab.services.ProfileQueryService
import com.rustyrazorblade.easydblab.services.ProfileSeries
import com.rustyrazorblade.easydblab.services.Profiler
import com.rustyrazorblade.easydblab.services.profilereads.pyroscope.PyroscopeTypes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import java.time.Instant

/**
 * `profiling services` end to end over a fake profile port: what it asks for, what the text and
 * the JSON print, and what an empty window, a backend failure and a telemetry-redirect cluster do.
 * The clock and zone are fixed.
 */
class ProfilingServicesTest : BaseKoinTest() {
    private companion object {
        val NOW: Instant = Instant.parse("2026-12-19T18:00:00Z")
        const val DEFAULT_WINDOW_START = "2026-12-19T09:00:00-08:00"
        const val DEFAULT_WINDOW_END = "2026-12-19T10:00:00-08:00"

        /** What a cluster with async-profiler and eBPF on two db nodes sends. */
        val CASSANDRA =
            listOf(
                ProfileSeries("cassandra", "db1", Profiler.ASPROF, null, PyroscopeTypes.ALLOC_IN_NEW_TLAB),
                ProfileSeries("cassandra", "db0", Profiler.EBPF, null, PyroscopeTypes.CPU),
                ProfileSeries("cassandra", "db0", Profiler.ASPROF, null, PyroscopeTypes.CPU),
            ).map { it.copy(kind = PyroscopeTypes.kindOf(it.nativeType)) }
    }

    private val profiles = FakeProfileQueryService()

    override fun additionalTestModules(): List<Module> =
        listOf(
            TestModules.fixedTimeModule(),
            module { single<ProfileQueryService> { profiles } },
        )

    @BeforeEach
    fun seedCluster() {
        getKoin().get<ClusterStateManager>().replace(clusterState(InitConfig(target = AwsInitConfig())))
    }

    private fun clusterState(initConfig: InitConfig) =
        ClusterState(
            name = "test-cluster",
            clusterId = "c1",
            initConfig = initConfig,
            target = TestProfiles.awsTarget(),
        )

    private fun services(configure: ProfilingServices.() -> Unit = {}): String =
        captureStdout { ProfilingServices().apply(configure).execute() }

    private fun failingServices(configure: ProfilingServices.() -> Unit = {}): String =
        captureStdout {
            assertThatThrownBy { ProfilingServices().apply(configure).execute() }.isInstanceOf(CommandFailedException::class.java)
        }

    @Test
    fun `it asks for this cluster over the last hour with the profiling read deadline`() {
        services()

        assertThat(profiles.seriesReads).containsExactly(
            FakeProfileQueryService.SeriesRead(
                ProfileCriteria.Filter(cluster = "test-cluster-c1"),
                TimeWindow(NOW.minusSeconds(3600), NOW),
                Constants.ProfilingQuery.READ_TIMEOUT,
            ),
        )
    }

    @Test
    fun `host narrows the read and the header`() {
        profiles.series = Result.success(CASSANDRA.filter { it.host == "db0" })

        val printed = services { host = "db0" }

        assertThat(profiles.seriesReads.single().criteria).isEqualTo(ProfileCriteria.Filter(cluster = "test-cluster-c1", host = "db0"))
        assertThat(printed.lines().first()).isEqualTo(
            "1 service sent profiles from host db0 between $DEFAULT_WINDOW_START and $DEFAULT_WINDOW_END.",
        )
    }

    @Test
    fun `the table lists each service with its hosts, profilers and short types`() {
        profiles.series = Result.success(CASSANDRA)

        assertThat(services()).isEqualTo(
            """
            |1 service sent profiles between $DEFAULT_WINDOW_START and $DEFAULT_WINDOW_END.
            |
            |SERVICE    HOSTS    PROFILERS    TYPES
            |cassandra  db0,db1  asprof,ebpf  cpu,alloc
            |
            """.trimMargin(),
        )
    }

    @Test
    fun `no service prints the window and the sources of profiles, and exits 0`() {
        val printed = services()

        assertThat(printed).isEqualTo(
            "No service sent profiles between $DEFAULT_WINDOW_START and $DEFAULT_WINDOW_END.\n${ProfilingSourcesText.TEXT}\n",
        )
    }

    @Test
    fun `the JSON is the profiling services v1 schema with every host and native type`() {
        profiles.series = Result.success(CASSANDRA)

        val printed = services { json = true }

        val golden = checkNotNull(javaClass.getResource("services-v1.json")) { "golden file missing" }.readText()
        assertThat(Json.parseToJsonElement(printed)).isEqualTo(Json.parseToJsonElement(golden))
    }

    @Test
    fun `a set with no service is null in the JSON`() {
        profiles.series = Result.success(listOf(ProfileSeries(null, null, null, null, "wall:wall:nanoseconds:cpu:nanoseconds")))

        val service =
            Json
                .parseToJsonElement(services { json = true })
                .jsonObject
                .getValue("services")
                .jsonArray
                .single()
                .jsonObject

        assertThat(service.getValue("service")).isEqualTo(JsonNull)
        assertThat(service.getValue("types").jsonArray).isEmpty()
        assertThat(service.getValue("profilers").jsonArray.map { it.toString() }).containsExactly("\"unknown\"")
    }

    @Test
    fun `a Pyroscope failure names Pyroscope and the window and fails the command`() {
        profiles.series =
            Result.failure(BackendReadException.BackendError("Pyroscope", "query", 400, "invalid matcher", "{cluster=\"test-cluster-c1\"}"))

        val printed = failingServices()

        assertThat(printed).contains(
            "Pyroscope service list of $DEFAULT_WINDOW_START to $DEFAULT_WINDOW_END failed with status 400: invalid matcher",
        )
    }

    @Test
    fun `a Pyroscope timeout gives the services advice and fails the command`() {
        profiles.series = Result.failure(BackendReadException.TimedOut("Pyroscope", "query"))

        val printed = failingServices()

        assertThat(printed).contains(
            "Pyroscope did not finish the service list of $DEFAULT_WINDOW_START to $DEFAULT_WINDOW_END in time.\n" +
                "Try a shorter --since, or --host.",
        )
    }

    @Test
    fun `a failure that is not a backend read still names the window and fails the command`() {
        profiles.series = Result.failure(IllegalStateException("boom"))

        assertThat(failingServices()).contains("Profile service list of $DEFAULT_WINDOW_START to $DEFAULT_WINDOW_END failed: boom")
    }

    @Test
    fun `a telemetry-redirect cluster is refused and nothing is read`() {
        getKoin().get<ClusterStateManager>().replace(
            clusterState(InitConfig(target = AwsInitConfig(), telemetryRedirect = TelemetryRedirect.fromBaseHost("10.0.0.9"))),
        )

        assertThatThrownBy { ProfilingServices().execute() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("telemetry-redirect")
        assertThat(profiles.seriesReads).isEmpty()
    }
}
