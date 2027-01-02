package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.providers.ssh.RemoteOperationsService
import com.rustyrazorblade.easydblab.ssh.Response
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.IOException
import java.time.Duration

/**
 * When the Tempo drain decides every received span is in S3. Tempo's `/metrics` is answered from a
 * queue, and the control node's WAL listing (over SSH) is faked.
 */
class TempoTailFlushTest {
    private val control = ClusterHost("54.0.0.1", "10.0.1.5", "control0", "us-west-2a")
    private val state = ClusterState(name = "lab")
    private val remoteOps = mock<RemoteOperationsService>()

    private fun metrics(
        created: Int,
        live: Int = 0,
    ) = ObservabilityResponse(
        200,
        """
        # TYPE tempo_live_store_live_traces gauge
        tempo_live_store_live_traces{tenant="acme"} $live
        tempo_live_store_live_traces{tenant="other"} 0
        tempo_live_store_traces_created_total{tenant="acme"} $created
        tempo_live_store_failed_flushes_total 3
        """.trimIndent(),
    )

    private fun walListing(vararg listings: String) {
        val stub = whenever(remoteOps.executeRemotely(any(), any(), any(), any()))
        listings.fold(stub) { acc, listing -> acc.thenReturn(Response(listing)) }
    }

    private fun drain(
        http: RecordingObservabilityHttp,
        timeout: Duration = Duration.ofSeconds(5),
        progress: FlushProgress = FlushProgress(FlushStep.TEMPO_LIVE_TRACES, "tempo"),
    ) = TempoTailFlush(http, remoteOps, FlushTimeouts(tempoDrain = timeout), pollInterval = Duration.ofMillis(10))
        .flush(control, state, progress)

    @Test
    fun `a metric series is read per label set`() {
        val body = metrics(created = 7, live = 2).body

        assertThat(TempoTailFlush.series(body, TempoTailFlush.LIVE_TRACES))
            .containsExactlyInAnyOrderEntriesOf(mapOf("{tenant=\"acme\"}" to 2.0, "{tenant=\"other\"}" to 0.0))
        assertThat(TempoTailFlush.series(body, TempoTailFlush.TRACES_CREATED).values).containsExactly(7.0)
    }

    /** A sample may end with a timestamp, and a label value may hold a space: neither is the value or part of the key. */
    @Test
    fun `a sample with a trailing timestamp is read by its value`() {
        val body = "tempo_live_store_live_traces{tenant=\"acme lab\"} 2 1700000000000\ntempo_live_store_live_traces\t0\t1700000000000"

        assertThat(TempoTailFlush.series(body, TempoTailFlush.LIVE_TRACES))
            .containsExactlyInAnyOrderEntriesOf(mapOf("{tenant=\"acme lab\"}" to 2.0, "" to 0.0))
    }

    /** With a timestamp on every sample, the live-traces gauge reads 0, not the timestamp, so the drain ends. */
    @Test
    fun `the drain finishes when Tempo's metrics carry timestamps`() {
        val stamped =
            ObservabilityResponse(
                200,
                """
                # TYPE tempo_live_store_live_traces gauge
                tempo_live_store_live_traces{tenant="acme"} 0 1700000000000
                tempo_live_store_traces_created_total{tenant="acme"} 7 1700000000000
                tempo_live_store_failed_flushes_total 0 1700000000000
                """.trimIndent(),
            )
        val http = RecordingObservabilityHttp(stamped, stamped)
        walListing("blocks/acme/01HDONE/meta.json\nblocks/acme/01HDONE/flushed")

        assertThat(drain(http, timeout = Duration.ofSeconds(30))).isEqualTo(SignalReport.Traces)
        assertThat(http.calls).hasSize(2)
    }

    @Test
    fun `the drain waits while traces are live or still being created, then for every block to be flushed`() {
        val http =
            RecordingObservabilityHttp(
                metrics(created = 5, live = 1),
                metrics(created = 6),
                // A reading of 0 whose created count still moved can be stale: keep waiting.
                metrics(created = 7),
                metrics(created = 7),
            )
        walListing(
            "01HWAL+acme+vParquet4/meta.json\nblocks/acme/01HDONE/meta.json\nblocks/acme/01HDONE/flushed",
            "blocks/acme/01HDONE/meta.json\nblocks/acme/01HDONE/flushed\nblocks/acme/01HNEW/meta.json",
            "blocks/acme/01HDONE/meta.json\nblocks/acme/01HDONE/flushed\nblocks/acme/01HNEW/meta.json\nblocks/acme/01HNEW/flushed",
        )

        assertThat(drain(http)).isEqualTo(SignalReport.Traces)
        assertThat(http.calls).hasSize(4)
    }

    /** A dropped connection to Tempo during the drain is a checked IOException; the drain must ride it out. */
    @Test
    fun `a metrics read that fails with an IOException is retried`() {
        val recorded = RecordingObservabilityHttp(metrics(created = 7), metrics(created = 7))
        var failures = 1
        val http =
            object : ObservabilityHttp by recorded {
                override fun get(
                    port: Int,
                    pathAndQuery: String,
                    timeout: Duration,
                ): ObservabilityResponse {
                    if (failures-- > 0) throw IOException("unexpected end of stream")
                    return recorded.get(port, pathAndQuery, timeout)
                }
            }
        walListing("blocks/acme/01HDONE/meta.json\nblocks/acme/01HDONE/flushed")

        val report =
            TempoTailFlush(http, remoteOps, FlushTimeouts(tempoDrain = Duration.ofSeconds(5)), pollInterval = Duration.ofMillis(10))
                .flush(control, state, FlushProgress(FlushStep.TEMPO_LIVE_TRACES, "tempo"))

        assertThat(report).isEqualTo(SignalReport.Traces)
        assertThat(recorded.calls).hasSize(2)
    }

    @Test
    fun `a Tempo still receiving spans times out, reporting live traces and the failure counters`() {
        val http = RecordingObservabilityHttp(*(1..1000).map { metrics(created = it, live = 1) }.toTypedArray())
        val progress = FlushProgress(FlushStep.TEMPO_LIVE_TRACES, "tempo")

        assertThatThrownBy { drain(http, timeout = Duration.ofMillis(200), progress = progress) }
            .hasMessageContaining("still receives or holds traces")
            .hasMessageContaining("tenant=\"acme\"")
            .hasMessageContaining("tempo_live_store_failed_flushes_total")
        assertThat(progress.step).isEqualTo(FlushStep.TEMPO_LIVE_TRACES)
        assertThat(progress.backends).containsEntry("tempo", BackendState.RUNNING)
    }

    /** What Tempo 3.0.3 exposes before its first span: the live store's metrics, but no per-tenant series. */
    private val noTenantYet =
        ObservabilityResponse(
            200,
            """
            tempo_live_store_blocks_completed_total 0
            tempo_live_store_complete_queue_length 0
            tempo_live_store_failed_completions_total 0
            tempo_live_store_ready 1
            """.trimIndent(),
        )

    @Test
    fun `a Tempo that never received a span has no live-traces series and drains at once`() {
        walListing("")

        assertThat(drain(RecordingObservabilityHttp(noTenantYet, noTenantYet))).isEqualTo(SignalReport.Traces)
    }

    @Test
    fun `an exposition with neither the live-traces series nor the live store's queue fails the drain, naming both`() {
        val notTempo = ObservabilityResponse(200, "go_goroutines 12\nprocess_open_fds 40")
        val http = RecordingObservabilityHttp(*(1..1000).map { notTempo }.toTypedArray())
        val progress = FlushProgress(FlushStep.TEMPO_LIVE_TRACES, "tempo")
        walListing("")

        assertThatThrownBy { drain(http, timeout = Duration.ofMillis(200), progress = progress) }
            .hasMessageContaining(TempoTailFlush.LIVE_TRACES)
            .hasMessageContaining(TempoTailFlush.COMPLETE_QUEUE)
        assertThat(progress.step).isEqualTo(FlushStep.TEMPO_LIVE_TRACES)
    }

    @Test
    fun `an unflushed block past the timeout fails the block wait and names it`() {
        val http = RecordingObservabilityHttp(metrics(created = 1), metrics(created = 1), metrics(created = 1))
        walListing("blocks/acme/01HSTUCK/meta.json")

        assertThatThrownBy { drain(http, timeout = Duration.ofMillis(200)) }
            .hasMessageContaining("blocks/acme/01HSTUCK")
    }

    @Test
    fun `an empty head with no meta json and a completed WAL block are drained`() {
        assertThat(TempoTailFlush.drained(listOf())).isTrue()
        // Completion renames the WAL block's meta.json to meta.deleted.json, which the listing does not match.
        assertThat(TempoTailFlush.drained(listOf("blocks/acme/01HDONE/meta.json", "blocks/acme/01HDONE/flushed"))).isTrue()
    }

    @Test
    fun `a head block with a meta json is not drained`() {
        assertThat(TempoTailFlush.drained(listOf("01HWAL+acme+vParquet4/meta.json"))).isFalse()
        assertThat(TempoTailFlush.pendingWalBlocks(listOf("01HWAL+acme+vParquet4/meta.json"))).containsExactly("01HWAL+acme+vParquet4")
    }

    @Test
    fun `a local block with a meta json and no flushed marker is not drained`() {
        val listing = listOf("blocks/acme/01HA/meta.json", "blocks/acme/01HA/flushed", "blocks/acme/01HB/meta.json")

        assertThat(TempoTailFlush.drained(listing)).isFalse()
        assertThat(TempoTailFlush.unflushedBlocks(listing)).containsExactly("blocks/acme/01HB")
    }
}
