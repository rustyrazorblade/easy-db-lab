package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.exceptions.ConfigurationException
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.SerializationException
import java.io.File
import java.io.IOException

/**
 * Resolves the endpoints of a target kit into `<prefix>_*` environment variables.
 *
 * When a bench kit starts with a kit-ref arg (e.g. --target clickhouse), this service
 * reads the target kit's kit.yaml from its workspace directory and produces env vars
 * such as TARGET_JDBC_URL, TARGET_PG_HOST, and TARGET_MYSQL_HOST. The bench kit's
 * start script uses these vars without needing to know which database it is targeting.
 * A kit-ref arg with its own prefix (`--visibility`, prefix `VISIBILITY`) gets `VISIBILITY_*`.
 */
interface KitEndpointResolver {
    /**
     * Reads [targetKitDir]'s kit.yaml and returns `<prefix>_*` env vars for each declared
     * endpoint, resolving host IPs from [clusterState]. For [UnservedEndpoints.FAIL] it throws
     * [ConfigurationException] naming the kit and the file when the kit.yaml is missing or cannot be
     * read or decoded; for [UnservedEndpoints.OMIT] it logs that and returns an empty map. A NodePort endpoint whose node type has
     * no node is left out. An endpoint served by one pod that no pod serves is handled by
     * [unserved]: [UnservedEndpoints.FAIL] throws [TargetEndpointNotServedException], because the
     * target kit is not running and the bench kit must not start against a node that does not
     * serve it; [UnservedEndpoints.OMIT] leaves its vars out.
     */
    fun resolveTargetVars(
        targetKitDir: File,
        clusterState: ClusterState,
        unserved: UnservedEndpoints = UnservedEndpoints.FAIL,
        prefix: String = Constants.Kit.DEFAULT_KIT_REF_PREFIX,
    ): Map<String, String>
}

/**
 * What [KitEndpointResolver.resolveTargetVars] does with a target endpoint, served by one pod,
 * that no pod serves. A phase that works against the target fails; a teardown phase (`stop`,
 * `uninstall`) removes what the bench kit made, and runs after its target is stopped.
 */
enum class UnservedEndpoints {
    /** Fail the phase before its steps run. */
    FAIL,

    /** Leave the endpoint's vars out and run the phase. */
    OMIT,
}

/**
 * Reads the target kit's `kit.yaml` and turns each endpoint into `<prefix>_*` vars at the addresses
 * [endpointHost] resolves: every node of the endpoint's node type, or for an endpoint served by one
 * pod the node that runs that pod, so a bench kit never targets a node that does not serve. A
 * single-address endpoint uses the first address; a CQL endpoint lists them all.
 */
class DefaultKitEndpointResolver(
    private val endpointHost: KitEndpointHost,
) : KitEndpointResolver {
    private val log = KotlinLogging.logger {}

    override fun resolveTargetVars(
        targetKitDir: File,
        clusterState: ClusterState,
        unserved: UnservedEndpoints,
        prefix: String,
    ): Map<String, String> {
        val configFile = File(targetKitDir, Constants.Kit.CONFIG_FILE)
        if (!configFile.isFile) {
            return unusable(targetKitDir, unserved, "Target kit '${targetKitDir.name}' is not installed: ${configFile.path} does not exist")
        }

        val kitConfig =
            try {
                installConfigYaml.decodeFromString(KitConfig.serializer(), configFile.readText())
            } catch (e: IOException) {
                return unparseable(targetKitDir, configFile, unserved, e)
            } catch (e: SerializationException) {
                return unparseable(targetKitDir, configFile, unserved, e)
            } catch (e: IllegalArgumentException) {
                // KitConfig's own checks, run as it is decoded.
                return unparseable(targetKitDir, configFile, unserved, e)
            }

        val sqlCap = kitConfig.capabilities.firstOrNull { it.type == "sql" }
        val lookup = endpointHost.once()
        return kitConfig.endpoints
            .flatMap { endpoint ->
                when (val found = lookup.lookup(endpoint, targetKitDir.name, kitConfig.namespace, clusterState.hosts)) {
                    is KitEndpointHost.Lookup.Served -> varsAt(found.addresses, endpoint, sqlCap, targetKitDir.name, prefix)
                    is KitEndpointHost.Lookup.Unserved ->
                        when (unserved) {
                            UnservedEndpoints.FAIL ->
                                throw TargetEndpointNotServedException.forKit(targetKitDir.name, endpoint.name, found.reason)
                            UnservedEndpoints.OMIT -> {
                                log.debug { "No TARGET_* vars for '${targetKitDir.name}' endpoint '${endpoint.name}': ${found.reason}" }
                                emptyList()
                            }
                        }
                }
            }.toMap()
    }

    /** A target kit.yaml that cannot be read or decoded; see [unusable]. */
    private fun unparseable(
        targetKitDir: File,
        configFile: File,
        unserved: UnservedEndpoints,
        e: Exception,
    ): Map<String, String> =
        unusable(
            targetKitDir,
            unserved,
            "Target kit '${targetKitDir.name}': cannot read ${configFile.path}: ${e.message ?: e.javaClass.simpleName}",
            e,
        )

    /**
     * A target kit.yaml that is missing or cannot be decoded fails a [UnservedEndpoints.FAIL] phase
     * here, naming the kit and the file: with no `<prefix>_*` vars the script would fail later on an
     * unset variable. A teardown phase ([UnservedEndpoints.OMIT]) logs it and runs with no vars.
     */
    private fun unusable(
        targetKitDir: File,
        unserved: UnservedEndpoints,
        problem: String,
        cause: Exception? = null,
    ): Map<String, String> =
        when (unserved) {
            UnservedEndpoints.FAIL -> throw ConfigurationException(problem, cause)
            UnservedEndpoints.OMIT -> {
                log.warn(cause) { "$problem; no vars injected for '${targetKitDir.name}'" }
                emptyMap()
            }
        }

    /**
     * The `<prefix>_*` vars of [endpoint] served at [addresses], or none when its node type has no
     * node: routine, because a kit declares endpoints on several node types.
     */
    private fun varsAt(
        addresses: List<String>,
        endpoint: KitEndpoint,
        sqlCap: KitCapability?,
        kitName: String,
        prefix: String,
    ): List<Pair<String, String>> {
        if (addresses.isEmpty()) {
            log.debug { "No ${prefix}_* vars for '$kitName' endpoint '${endpoint.name}': no ${endpoint.nodeType} nodes" }
            return emptyList()
        }
        return endpoint.toVars(prefix, addresses, sqlCap).toList()
    }
}

/**
 * The kit-ref target [targetKit] does not serve [endpointName] now, for [reason]; [remedy] says what
 * the user does about it. The kit phase that asked for the target's vars fails before its steps run.
 *
 * For an installed kit the endpoint is one served by one pod that no pod serves, and the remedy
 * starts the kit ([forKit]). For a reserved target (`cassandra`, `opensearch`) the endpoint is its
 * endpoint type and the remedy comes from the provider's [com.rustyrazorblade.easydblab.configuration.ClusterDatastores].
 */
class TargetEndpointNotServedException(
    val targetKit: String,
    val endpointName: String,
    val reason: String,
    val remedy: String,
) : IllegalStateException("Target '$targetKit' does not serve endpoint '$endpointName': $reason. $remedy.") {
    companion object {
        /** The failure for installed kit [targetKit], whose remedy is to start it and check its status. */
        fun forKit(
            targetKit: String,
            endpointName: String,
            reason: String,
        ): TargetEndpointNotServedException =
            TargetEndpointNotServedException(
                targetKit,
                endpointName,
                reason,
                "Start it with '$targetKit start' and check it with '$targetKit status'",
            )
    }
}
