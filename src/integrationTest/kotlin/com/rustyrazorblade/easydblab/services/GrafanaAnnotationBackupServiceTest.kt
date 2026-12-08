package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Integration tests for [DefaultGrafanaAnnotationBackupService].
 *
 * The service is driven against a [MockWebServer] standing in for Grafana's `GET /api/annotations`,
 * with a captured [ObjectStore] to assert what is uploaded and where. The tests pin the account-level
 * destination (outside any cluster prefix), the reported URI and count, and the fail-fast behavior
 * when no S3 bucket is configured.
 */
class GrafanaAnnotationBackupServiceTest : BaseKoinTest() {
    private lateinit var mockWebServer: MockWebServer
    private val objectStore = InMemoryObjectStore()
    private lateinit var service: DefaultGrafanaAnnotationBackupService

    private val controlHost =
        ClusterHost(
            publicIp = "127.0.0.1",
            privateIp = "10.0.1.1",
            alias = "control0",
            availabilityZone = "us-west-2a",
            instanceId = "i-control",
        )

    private fun clusterState(bucket: String?) =
        ClusterState(
            name = "perf-test",
            clusterId = "c0ffee",
            s3Bucket = bucket,
            initConfig = InitConfig(target = AwsInitConfig(), tenant = "acme"),
            target = TestProfiles.awsTarget(),
            hosts = mapOf(ServerType.Control to listOf(controlHost)),
        )

    @BeforeEach
    fun setup() {
        mockWebServer = MockWebServer()
        mockWebServer.start()

        val interceptor =
            Interceptor { chain ->
                val original = chain.request()
                val redirected =
                    original.url
                        .newBuilder()
                        .host(mockWebServer.hostName)
                        .port(mockWebServer.port)
                        .build()
                chain.proceed(original.newBuilder().url(redirected).build())
            }
        val grafanaService =
            DefaultGrafanaClient(
                eventBus = getKoin().get<EventBus>(),
                okHttpClient = OkHttpClient.Builder().addInterceptor(interceptor).build(),
            )
        service =
            DefaultGrafanaAnnotationBackupService(
                grafanaService,
                ObjectStoreFiles(objectStore, getKoin().get<EventBus>()),
                getKoin().get<EventBus>(),
            )
    }

    @AfterEach
    fun tearDown() {
        mockWebServer.close()
    }

    @Test
    fun `backup uploads annotations to the account-level location and reports the URI and count`() {
        val annotationsJson = """[{"id":1,"text":"a"},{"id":2,"text":"b"}]"""
        mockWebServer.enqueue(MockResponse(code = 200, body = annotationsJson))
        val events = mutableListOf<Event>()
        getKoin().get<EventBus>().addListener(
            object : EventListener {
                override fun onEvent(envelope: EventEnvelope) {
                    events.add(envelope.event)
                }

                override fun close() = Unit
            },
        )

        val result = service.backup(controlHost, clusterState("acct-bucket")).getOrThrow()

        val stored = objectStore.list(ClusterStoragePath.root("acct-bucket")).single()

        // The exact JSON Grafana returned is uploaded verbatim.
        assertThat(objectStore.get(stored.path).toString(Charsets.UTF_8)).isEqualTo(annotationsJson)
        assertThat(result.path).isEqualTo(stored.path)
        // The tenant's annotations directory, named by time and cluster.
        assertThat(stored.path.getKey())
            .matches("grafana/annotations/acme/\\d{8}-\\d{6}_perf-test-c0ffee\\.json")
        assertThat(result.annotationCount).isEqualTo(2)
        // The events name the stored object by the store's own URI.
        val uri = objectStore.uriOf(stored.path)
        assertThat(uri).startsWith("mem://acct-bucket/grafana/annotations/acme/")
        assertThat(events.filterIsInstance<Event.Backup.GrafanaAnnotationsBackupStarting>().single().uri).isEqualTo(uri)
        assertThat(events.filterIsInstance<Event.Backup.GrafanaAnnotationsBackupComplete>().single())
            .isEqualTo(Event.Backup.GrafanaAnnotationsBackupComplete(uri, 2))

        val request = mockWebServer.takeRequest()
        assertThat(request.url.encodedPath).isEqualTo("/api/annotations")
        assertThat(request.method).isEqualTo("GET")
    }

    @Test
    fun `backup captures more than Grafana's default page size and requests the high limit`() {
        // 150 annotations — more than Grafana's default limit of 100. A backup that relied on the
        // default would capture only the first 100 and report that count as complete.
        val annotationsJson = (1..150).joinToString(",", "[", "]") { """{"id":$it,"text":"a$it"}""" }
        mockWebServer.enqueue(MockResponse(code = 200, body = annotationsJson))

        val result = service.backup(controlHost, clusterState("acct-bucket")).getOrThrow()

        // All 150 are captured, not truncated to the default 100.
        assertThat(result.annotationCount).isEqualTo(150)

        // The request must ask for the high explicit limit rather than relying on Grafana's default.
        val request = mockWebServer.takeRequest()
        assertThat(request.url.encodedPath).isEqualTo("/api/annotations")
        assertThat(request.url.queryParameter("limit"))
            .isEqualTo(Constants.Grafana.ANNOTATION_FETCH_LIMIT.toString())
    }

    @Test
    fun `a response that fills the requested limit fails rather than reporting a truncated backup`() {
        // Exactly the requested limit came back, so more annotations may exist that this call did not
        // return. Reporting this as a complete backup would silently drop data.
        val fullPage =
            (1..Constants.Grafana.ANNOTATION_FETCH_LIMIT)
                .joinToString(",", "[", "]") { """{"id":$it}""" }
        mockWebServer.enqueue(MockResponse(code = 200, body = fullPage))

        val result = service.backup(controlHost, clusterState("acct-bucket"))

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull())
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("truncated")
        // Nothing is uploaded, so a truncated capture is never persisted as if it were complete.
        assertThat(objectStore.list(ClusterStoragePath.root("acct-bucket"))).isEmpty()
    }

    @Test
    fun `backup fails fast with the run-up-first message when no bucket is configured`() {
        val result = service.backup(controlHost, clusterState(null))

        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull())
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("Run 'easy-db-lab up' first")
        assertThat(objectStore.list(ClusterStoragePath.root("acct-bucket"))).isEmpty()
    }
}
