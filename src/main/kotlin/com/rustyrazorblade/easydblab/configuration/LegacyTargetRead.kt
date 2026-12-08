package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.configuration.aws.AwsInfrastructure
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsLocation
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Reads a `state.json` written before the target was recorded (#1270): every such workspace is on
 * AWS, so its target is the active profile at an [AwsLocation] in the region the file records.
 *
 * The region is `initConfig.region`, or `infrastructure.region` only when the file has no
 * `initConfig`; with neither the read fails. The flat AWS fields of `initConfig` move under
 * `initConfig.target`, and the top-level VPC, network, EMR and OpenSearch fields under
 * `target.infrastructure`. It reads only the name of the active profile, never the profile itself,
 * and never writes: the next save records the target.
 *
 * It writes the AWS location and infrastructure only as JSON, through their `TYPE` constants, and
 * reads the init settings' field names from their serializer, so `TargetBranchingTest` holds for it
 * with no exception. It is deleted in the last Phase 5 PR (#1062), when no pre-4b workspace is alive,
 * together with the legacy fallbacks of `bin/state-json.sh`, which read an unsaved pre-4b file.
 *
 * The target's profile is the active one, because a pre-4b file records none, so the workspace check
 * compares only the location of a pre-4b workspace until it is saved.
 *
 * @param activeProfile the name of the active profile, read at each legacy read
 */
class LegacyTargetRead(
    private val activeProfile: () -> String,
) : LegacyStateRead {
    override fun migrate(tree: JsonObject): JsonObject {
        if (TARGET in tree) return tree
        val initConfig = tree[INIT_CONFIG] as? JsonObject
        val target =
            JsonObject(
                mapOf(
                    "profile" to JsonPrimitive(activeProfile()),
                    "location" to typed(AwsLocation.TYPE, mapOf("region" to JsonPrimitive(region(tree, initConfig)))),
                    INFRASTRUCTURE to infrastructure(tree),
                ),
            )
        val moved = (tree - LEGACY_INFRASTRUCTURE_KEYS) + (TARGET to target)
        return JsonObject(initConfig?.let { moved + (INIT_CONFIG to initConfigWithTarget(it)) } ?: moved)
    }

    /**
     * The region the legacy file records; see the class KDoc for the order. A file with none fails
     * naming the missing fields and no remedy: the workspace check adds the one way out, a new
     * workspace or `clean`, and a restore names the backed-up file.
     */
    private fun region(
        tree: JsonObject,
        initConfig: JsonObject?,
    ): String {
        val recorded =
            if (initConfig != null) {
                initConfig.string(REGION)
            } else {
                (tree[INFRASTRUCTURE] as? JsonObject)?.string(REGION)
            }
        return recorded?.takeIf { it.isNotBlank() }
            ?: throw SerializationException(
                "the file records no target and no region to build one from (no initConfig.region, " +
                    "and no infrastructure.region in a state without initConfig)",
            )
    }

    /** The AWS infrastructure of the legacy top-level fields, or null when the file records none of them. */
    private fun infrastructure(tree: JsonObject): JsonElement {
        // A legacy infrastructure that held only the region records no network.
        val network = (tree[INFRASTRUCTURE] as? JsonObject)?.let { JsonObject(it - REGION) }?.takeIf { it.isNotEmpty() }
        val fields =
            mapOf(
                "vpcId" to tree["vpcId"],
                // false is the default, so a file holding only `vpcSupplied: false` records no infrastructure;
                // any other value is kept, so a malformed one fails the decode.
                "vpcSupplied" to tree["vpcSupplied"]?.takeIf { (it as? JsonPrimitive)?.booleanOrNull != false },
                "network" to network,
                "emrCluster" to tree["emrCluster"],
                "openSearchDomain" to tree["openSearchDomain"],
            ).filterValues { it != null && it != JsonNull }.mapValues { (_, value) -> checkNotNull(value) }
        return if (fields.isEmpty()) JsonNull else typed(AwsInfrastructure.TYPE, fields)
    }

    /** [initConfig] without its region, and with its flat AWS fields under `target`. */
    private fun initConfigWithTarget(initConfig: JsonObject): JsonObject {
        val aws = initConfig.filterKeys { it in AWS_INIT_KEYS }
        return JsonObject(initConfig - AWS_INIT_KEYS - REGION + (TARGET to typed(AwsInitConfig.TYPE, aws)))
    }

    private fun typed(
        type: String,
        fields: Map<String, JsonElement>,
    ): JsonObject = JsonObject(mapOf(TYPE to JsonPrimitive(type)) + fields)

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private companion object {
        const val TARGET = "target"
        const val INIT_CONFIG = "initConfig"
        const val INFRASTRUCTURE = "infrastructure"
        const val REGION = "region"
        const val TYPE = "type"

        /** The top-level fields of a legacy file that move under `target.infrastructure`. */
        val LEGACY_INFRASTRUCTURE_KEYS = setOf("vpcId", "vpcSupplied", "emrCluster", "openSearchDomain", INFRASTRUCTURE)

        /** The flat `initConfig` fields of a legacy file that move under `initConfig.target`. */
        val AWS_INIT_KEYS: Set<String> =
            AwsInitConfig.serializer().descriptor.let { descriptor ->
                (0 until descriptor.elementsCount).map(descriptor::getElementName).toSet()
            }
    }
}
