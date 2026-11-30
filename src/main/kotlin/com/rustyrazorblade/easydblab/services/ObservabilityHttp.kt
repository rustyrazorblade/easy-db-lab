package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.proxy.HttpClientFactory
import com.rustyrazorblade.easydblab.proxy.SocksProxyService
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/** A response from an observability service on the control node: its status code and body. */
data class ObservabilityResponse(
    val code: Int,
    val body: String,
)

/**
 * The one path from this tool to the observability services on the control node (Mimir, Loki).
 *
 * Every request goes to the control node's private address, carries the cluster's tenant in
 * `X-Scope-OrgID`, and — unless Tailscale reaches the private address directly — travels through
 * the SOCKS tunnel, which the per-client proxy selector of [HttpClientFactory] uses. The JVM-wide
 * socks properties are never touched. Readers (`logs query`, `spark logs`, `metrics stream`) and the
 * teardown flush all go through it, so none of them can forget the tenant.  [DefaultObservabilityHttp]
 * starts or reuses the tunnel per request; `metrics stream` uses [RoutedObservabilityHttp], which only
 * reuses the recorded one.
 */
interface ObservabilityHttp {
    /** GETs [pathAndQuery] from the service on [port], waiting up to [timeout] for the answer. */
    fun get(
        port: Int,
        pathAndQuery: String,
        timeout: Duration = DEFAULT_TIMEOUT,
    ): ObservabilityResponse

    /** POSTs [body] as [contentType] to [path] on the service on [port], waiting up to [timeout]. */
    fun post(
        port: Int,
        path: String,
        body: String = "",
        contentType: String = "application/json",
        timeout: Duration = DEFAULT_TIMEOUT,
    ): ObservabilityResponse

    companion object {
        /** The wait for an ordinary query. */
        val DEFAULT_TIMEOUT: Duration = Duration.ofSeconds(30)
    }
}

/**
 * [ObservabilityHttp] over the cluster's proxied OkHttp client.
 *
 * @property httpClientFactory the cluster HTTP client, with the SOCKS selector installed on it alone.
 * @property socksProxyService opens the tunnel when Tailscale is not active.
 * @property clusterStateManager the control node and the tenant.
 */
class DefaultObservabilityHttp(
    private val httpClientFactory: HttpClientFactory,
    private val socksProxyService: SocksProxyService,
    private val clusterStateManager: ClusterStateManager,
) : ObservabilityHttp {
    override fun get(
        port: Int,
        pathAndQuery: String,
        timeout: Duration,
    ): ObservabilityResponse = send(port, pathAndQuery, timeout) { it.get() }

    override fun post(
        port: Int,
        path: String,
        body: String,
        contentType: String,
        timeout: Duration,
    ): ObservabilityResponse = send(port, path, timeout) { it.post(body.toRequestBody(contentType.toMediaType())) }

    private fun send(
        port: Int,
        pathAndQuery: String,
        timeout: Duration,
        method: (Request.Builder) -> Request.Builder,
    ): ObservabilityResponse {
        val clusterState = clusterStateManager.load()
        val controlHost: ClusterHost =
            clusterState.getControlHost() ?: error("No control node found. Please ensure the environment is running.")
        if (clusterState.networkMode.needsTunnel) {
            socksProxyService.ensureRunning(controlHost)
        }
        return httpClientFactory
            .createClient()
            .controlNodeCall(ControlNodeTarget(controlHost.privateIp, clusterState.tenant()), port, pathAndQuery, timeout, method)
    }
}

/** Where a control-node request goes: the control node's private address, in a tenant. */
internal data class ControlNodeTarget(
    val privateIp: String,
    val tenant: String,
)

/**
 * Sends one request to the service on [port] of [target] with this client, carrying the tenant in
 * `X-Scope-OrgID`, waiting up to [timeout] for the answer.  Every [ObservabilityHttp] builds its
 * requests here, so they all send the same URL, header and timeouts.
 */
internal fun OkHttpClient.controlNodeCall(
    target: ControlNodeTarget,
    port: Int,
    pathAndQuery: String,
    timeout: Duration,
    method: (Request.Builder) -> Request.Builder,
): ObservabilityResponse {
    val request =
        method(Request.Builder().url("http://${target.privateIp}:$port$pathAndQuery"))
            .header(Constants.Observability.TENANT_HEADER, target.tenant)
            .build()
    val client =
        newBuilder()
            .readTimeout(timeout)
            .callTimeout(Duration.ZERO)
            .build()
    return client.newCall(request).awaitInterruptibly()
}

/**
 * Sends this call and waits for its answer, ending the call when the waiting thread is interrupted.
 *
 * A blocking `execute()` does not return when its thread is interrupted: the thread sits in a socket
 * read until the read timeout, so a stop signal that interrupts the command thread (`metrics stream`)
 * would wait that long for a stuck query.  The call runs on the client's dispatcher instead, and an
 * interrupt of the waiting thread cancels it, which closes its socket.
 *
 * @throws InterruptedIOException when the waiting thread is interrupted; its interrupt flag stays set
 * @throws IOException when the call fails
 */
private fun Call.awaitInterruptibly(): ObservabilityResponse {
    val answer = CompletableFuture<ObservabilityResponse>()
    enqueue(
        object : Callback {
            override fun onFailure(
                call: Call,
                e: IOException,
            ) {
                answer.completeExceptionally(e)
            }

            override fun onResponse(
                call: Call,
                response: Response,
            ) {
                runCatching { response.use { ObservabilityResponse(it.code, it.body.string()) } }
                    .onSuccess { answer.complete(it) }
                    .onFailure { answer.completeExceptionally(it) }
            }
        },
    )
    return try {
        answer.get()
    } catch (e: InterruptedException) {
        cancel()
        Thread.currentThread().interrupt()
        throw InterruptedIOException("interrupted while waiting for ${request().url}").apply { initCause(e) }
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    }
}
