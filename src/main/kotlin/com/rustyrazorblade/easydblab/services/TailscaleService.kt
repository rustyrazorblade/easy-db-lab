package com.rustyrazorblade.easydblab.services

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.Host
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.providers.ssh.RemoteOperationsService
import io.github.oshai.kotlinlogging.KotlinLogging
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.time.Duration
import java.util.concurrent.TimeUnit

private val log = KotlinLogging.logger {}

/**
 * Result of generating a Tailscale auth key, containing both the key value and its ID.
 */
data class TailscaleAuthKey(
    val key: String,
    val id: String,
)

/**
 * Exception thrown when Tailscale API operations fail: an error response, or an API that could not
 * be reached (the transport's [java.io.IOException] is the cause). The API methods of
 * [TailscaleService] throw nothing else, so callers catch only this.
 */
class TailscaleApiException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * Service for managing Tailscale VPN connections on cluster nodes.
 *
 * Tailscale provides secure mesh VPN access to the cluster. This service handles:
 * - OAuth authentication with Tailscale API to generate ephemeral auth keys
 * - Starting/stopping the Tailscale daemon on control nodes
 * - Advertising VPC CIDR as a subnet route for full cluster access
 *
 * The OAuth flow works as follows:
 * 1. Exchange client credentials for an access token
 * 2. Use the access token to generate an ephemeral auth key
 * 3. Use the auth key to authenticate the Tailscale daemon
 */
interface TailscaleService : AutoCloseable {
    /**
     * Generates an ephemeral Tailscale auth key using OAuth credentials.
     *
     * @param clientId Tailscale OAuth client ID
     * @param clientSecret Tailscale OAuth client secret
     * @param tag Device tag to apply (e.g., "tag:easy-db-lab"). Required for OAuth-based auth keys.
     * @return TailscaleAuthKey containing both the key value and its ID
     * @throws TailscaleApiException if the API request fails
     */
    fun generateAuthKey(
        clientId: String,
        clientSecret: String,
        tag: String,
    ): TailscaleAuthKey

    /**
     * Deletes a Tailscale auth key by ID.
     *
     * Deleting a key that is already gone succeeds, so a retried teardown is harmless.
     *
     * @param clientId Tailscale OAuth client ID
     * @param clientSecret Tailscale OAuth client secret
     * @param keyId The auth key ID to delete
     * @throws TailscaleApiException if the OAuth client lacks permission to delete auth keys, or
     *   the API request otherwise fails
     */
    fun deleteAuthKey(
        clientId: String,
        clientSecret: String,
        keyId: String,
    )

    /**
     * Deletes a device from the tailnet, identified by the node ID [getDeviceId] returned for it.
     *
     * Deleting a device that is already gone succeeds, so a retried teardown is harmless.
     *
     * @throws TailscaleApiException if the OAuth client lacks permission to delete devices, or
     *   the API request otherwise fails
     */
    fun deleteDevice(
        clientId: String,
        clientSecret: String,
        deviceId: String,
    )

    /**
     * Reads the tailnet node ID that [host] reports for itself (`Self.ID` of
     * `tailscale status --json`). The ID is what [deleteDevice] takes; the hostname is not
     * unique across clusters, since every cluster's control node registers as `control0`.
     */
    fun getDeviceId(host: Host): Result<String>

    /**
     * Starts Tailscale on the specified host and authenticates with the provided auth key.
     *
     * This method:
     * 1. Starts the tailscaled daemon
     * 2. Runs `tailscale up` with the auth key and subnet routes
     *
     * @param host The host to start Tailscale on
     * @param authKey The ephemeral auth key from generateAuthKey()
     * @param hostname The hostname to register with Tailscale (typically host.alias)
     * @param cidr The VPC CIDR to advertise as a subnet route
     * @return Result indicating success or failure
     */
    fun startTailscale(
        host: Host,
        authKey: String,
        hostname: String,
        cidr: String,
    ): Result<Unit>

    /**
     * Stops Tailscale on the specified host.
     *
     * This method runs `tailscale down` and stops the daemon.
     *
     * @param host The host to stop Tailscale on
     * @return Result indicating success or failure
     */
    fun stopTailscale(host: Host): Result<Unit>

    /**
     * Gets the Tailscale connection status on the specified host.
     *
     * @param host The host to check
     * @return Result containing the status output or failure details
     */
    fun getStatus(host: Host): Result<String>

    /**
     * Checks if Tailscale is currently connected on the specified host.
     *
     * @param host The host to check
     * @return Result containing true if connected, false otherwise
     */
    fun isConnected(host: Host): Result<Boolean>
}

/**
 * Default implementation of TailscaleService using OkHttp for API calls
 * and RemoteOperationsService for SSH commands.
 *
 * @param daemonStartupDelay Pause after starting `tailscaled` before authenticating, giving the
 *   daemon a moment to initialize. Defaults to [Constants.Tailscale.DAEMON_STARTUP_DELAY_MS] so
 *   production timing is unchanged; tests inject [Duration.ZERO] to run instantly.
 * @param httpClient Client for the Tailscale API. Tests inject one whose interceptor stands in
 *   for the API.
 */
class DefaultTailscaleService(
    private val remoteOps: RemoteOperationsService,
    private val eventBus: EventBus,
    private val daemonStartupDelay: Duration = Duration.ofMillis(Constants.Tailscale.DAEMON_STARTUP_DELAY_MS),
    private val httpClient: OkHttpClient =
        OkHttpClient
            .Builder()
            .connectTimeout(Constants.Tailscale.CONNECTION_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(Constants.Tailscale.READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build(),
) : TailscaleService {
    private val objectMapper: ObjectMapper = jacksonObjectMapper()

    override fun generateAuthKey(
        clientId: String,
        clientSecret: String,
        tag: String,
    ): TailscaleAuthKey =
        reachingApi("generate an auth key") {
            log.info { "Generating Tailscale auth key with tag: $tag" }

            // Step 1: Exchange client credentials for access token
            val accessToken = getAccessToken(clientId, clientSecret)

            // Step 2: Generate ephemeral auth key
            createAuthKey(accessToken, tag)
        }

    override fun deleteAuthKey(
        clientId: String,
        clientSecret: String,
        keyId: String,
    ) = deleteResource(
        clientId,
        clientSecret,
        DeletableResource(
            url = "${Constants.Tailscale.AUTH_KEYS_ENDPOINT}/$keyId",
            name = "Tailscale auth key $keyId",
            scope = Constants.Tailscale.AUTH_KEYS_SCOPE,
            manualRemoval = "revoke the key at https://login.tailscale.com/admin/settings/keys",
        ),
    )

    override fun deleteDevice(
        clientId: String,
        clientSecret: String,
        deviceId: String,
    ) = deleteResource(
        clientId,
        clientSecret,
        DeletableResource(
            url = "${Constants.Tailscale.DEVICE_ENDPOINT}/$deviceId",
            name = "Tailscale device $deviceId",
            scope = Constants.Tailscale.DEVICES_SCOPE,
            manualRemoval = "remove the device at https://login.tailscale.com/admin/machines",
        ),
    )

    /**
     * A Tailscale API resource [deleteResource] removes: its [url], the [name] logs and failures
     * call it by, the OAuth [scope] deleting it needs, and how to remove it by hand
     * ([manualRemoval]) when that scope is missing.
     */
    private data class DeletableResource(
        val url: String,
        val name: String,
        val scope: String,
        val manualRemoval: String,
    )

    /**
     * Deletes one Tailscale API resource with an OAuth token. A resource already gone (HTTP 404)
     * counts as deleted, so a retried cleanup is harmless. A 403 means the OAuth client lacks the
     * resource's scope, and the failure says how to grant it or remove the resource by hand.
     *
     * @throws TailscaleApiException on any other failure
     */
    private fun deleteResource(
        clientId: String,
        clientSecret: String,
        target: DeletableResource,
    ) = reachingApi("delete ${target.name}") {
        val resource = target.name
        log.info { "Deleting $resource" }

        val accessToken = getAccessToken(clientId, clientSecret)

        val request =
            Request
                .Builder()
                .url(target.url)
                .header("Authorization", "Bearer $accessToken")
                .delete()
                .build()

        httpClient.newCall(request).execute().use { response ->
            when {
                response.isSuccessful -> log.info { "$resource deleted" }
                response.code == Constants.HttpStatus.NOT_FOUND -> log.info { "$resource is already gone" }
                response.code == Constants.HttpStatus.FORBIDDEN ->
                    throw TailscaleApiException(
                        "The Tailscale OAuth client is not allowed to delete $resource " +
                            "(HTTP 403: ${response.body.string()}). Grant it the '${target.scope}' write scope at " +
                            "https://login.tailscale.com/admin/settings/oauth, or ${target.manualRemoval}.",
                    )
                else ->
                    throw TailscaleApiException("Failed to delete $resource: ${response.code} - ${response.body.string()}")
            }
        }
    }

    override fun getDeviceId(host: Host): Result<String> =
        runCatching {
            val response = remoteOps.executeRemotely(host, "sudo tailscale status --json", output = false)
            val status: Map<String, Any?> = objectMapper.readValue(response.text)
            val self = status["Self"] as? Map<*, *>
            self?.get("ID") as? String
                ?: throw TailscaleApiException(
                    "Tailscale on ${host.alias} reported no device ID of its own " +
                        "(BackendState ${status["BackendState"]}); it has not joined the tailnet.",
                )
        }

    /**
     * Runs a Tailscale API call, reporting an API that could not be reached as a
     * [TailscaleApiException] like any other API failure.
     */
    private inline fun <T> reachingApi(
        operation: String,
        call: () -> T,
    ): T =
        try {
            call()
        } catch (e: IOException) {
            throw TailscaleApiException("Failed to $operation: ${e.message}", e)
        }

    /**
     * Exchanges OAuth client credentials for an access token.
     */
    private fun getAccessToken(
        clientId: String,
        clientSecret: String,
    ): String {
        val requestBody =
            FormBody
                .Builder()
                .add("grant_type", "client_credentials")
                .add("client_id", clientId)
                .add("client_secret", clientSecret)
                .build()

        val request =
            Request
                .Builder()
                .url(Constants.Tailscale.OAUTH_TOKEN_ENDPOINT)
                .post(requestBody)
                .build()

        return httpClient.newCall(request).execute().use { response ->
            val body = parseSuccessfulResponse(response, "get OAuth access token")
            val tokenResponse: Map<String, Any> = objectMapper.readValue(body)
            tokenResponse["access_token"] as? String
                ?: throw TailscaleApiException("No access_token in response")
        }
    }

    /**
     * Creates an ephemeral auth key using the access token.
     */
    private fun createAuthKey(
        accessToken: String,
        tag: String,
    ): TailscaleAuthKey {
        val keyRequest =
            mapOf(
                "capabilities" to
                    mapOf(
                        "devices" to
                            mapOf(
                                "create" to
                                    mapOf(
                                        "reusable" to false,
                                        "ephemeral" to true,
                                        "preauthorized" to true,
                                        "tags" to listOf(tag),
                                    ),
                            ),
                    ),
                "expirySeconds" to Constants.Tailscale.AUTH_KEY_EXPIRY_SECONDS,
            )

        val requestBody =
            objectMapper
                .writeValueAsString(keyRequest)
                .toRequestBody("application/json".toMediaType())

        val request =
            Request
                .Builder()
                .url(Constants.Tailscale.AUTH_KEYS_ENDPOINT)
                .header("Authorization", "Bearer $accessToken")
                .post(requestBody)
                .build()

        return httpClient.newCall(request).execute().use { response ->
            val body = parseSuccessfulResponse(response, "create auth key")
            val keyResponse: Map<String, Any> = objectMapper.readValue(body)
            val key =
                keyResponse["key"] as? String
                    ?: throw TailscaleApiException("No key in response")
            val id =
                keyResponse["id"] as? String
                    ?: throw TailscaleApiException("No id in response")
            TailscaleAuthKey(key = key, id = id)
        }
    }

    /**
     * Parses and validates an HTTP response, returning the body on success.
     * @throws TailscaleApiException if the response indicates failure or has no body
     */
    private fun parseSuccessfulResponse(
        response: Response,
        operation: String,
    ): String {
        if (!response.isSuccessful) {
            val errorBody = response.body.string()
            throw TailscaleApiException("Failed to $operation: ${response.code} - $errorBody")
        }
        return response.body.string()
    }

    override fun startTailscale(
        host: Host,
        authKey: String,
        hostname: String,
        cidr: String,
    ): Result<Unit> =
        runCatching {
            eventBus.emit(Event.Tailscale.DaemonStarting(host.alias))

            // Enable the daemon for boot and start it now. `enable --now` makes tailscaled
            // boot-persistent so it auto-starts after a node reboot; without this the daemon
            // stays disabled and a control-node reboot silently kills all operator CLI and
            // observability access over the Tailscale subnet route.
            remoteOps.executeRemotely(
                host,
                "sudo systemctl enable --now tailscaled",
            )

            // Give the daemon a moment to initialize
            Thread.sleep(daemonStartupDelay.toMillis())

            // A subnet router forwards packets, and `tailscale up --advertise-routes` warns when
            // forwarding is off. K3s turns it on, but only once it starts, which is after this.
            // Persist it in a sysctl drop-in so a reboot keeps it, and apply it now.
            remoteOps.executeRemotely(host, ENABLE_IP_FORWARDING)

            eventBus.emit(Event.Tailscale.Authenticating(host.alias))

            // Authenticate and advertise routes
            // Note: secret=true to prevent auth key from being logged
            remoteOps.executeRemotely(
                host,
                "sudo tailscale up --authkey=$authKey --hostname=$hostname --advertise-routes=$cidr --accept-routes",
                secret = true,
            )

            log.info { "Tailscale started successfully on ${host.alias}" }
            eventBus.emit(Event.Tailscale.Connected(host.alias))
        }

    override fun stopTailscale(host: Host): Result<Unit> =
        runCatching {
            eventBus.emit(Event.Tailscale.Stopping(host.alias))

            // Disconnect from Tailscale network
            remoteOps.executeRemotely(
                host,
                "sudo tailscale down",
            )

            // Stop the daemon
            remoteOps.executeRemotely(
                host,
                "sudo systemctl stop tailscaled",
            )

            log.info { "Tailscale stopped on ${host.alias}" }
            eventBus.emit(Event.Tailscale.Stopped(host.alias))
        }

    override fun getStatus(host: Host): Result<String> =
        runCatching {
            val response =
                remoteOps.executeRemotely(
                    host,
                    "sudo tailscale status",
                )
            response.text
        }

    override fun isConnected(host: Host): Result<Boolean> =
        runCatching {
            val response =
                remoteOps.executeRemotely(
                    host,
                    "sudo tailscale status --json",
                    output = false,
                )

            if (response.text.isBlank()) {
                return@runCatching false
            }

            val status: Map<String, Any> = objectMapper.readValue(response.text)
            val backendState = status["BackendState"] as? String
            backendState == "Running"
        }

    private companion object {
        /** Writes the forwarding sysctl drop-in (overwriting, so reruns are idempotent) and loads it. */
        val ENABLE_IP_FORWARDING =
            "printf 'net.ipv4.ip_forward = 1\\nnet.ipv6.conf.all.forwarding = 1\\n' | " +
                "sudo tee ${Constants.Tailscale.IP_FORWARDING_SYSCTL_FILE} > /dev/null && " +
                "sudo sysctl -p ${Constants.Tailscale.IP_FORWARDING_SYSCTL_FILE}"
    }

    override fun close() {
        log.info { "Shutting down TailscaleService OkHttp client" }
        httpClient.dispatcher.executorService.shutdown()
        httpClient.connectionPool.evictAll()
    }
}
