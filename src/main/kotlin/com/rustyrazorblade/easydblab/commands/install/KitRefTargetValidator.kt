package com.rustyrazorblade.easydblab.commands.install

import com.rustyrazorblade.easydblab.services.KitArgSpec
import com.rustyrazorblade.easydblab.services.KitConfig
import com.rustyrazorblade.easydblab.services.KitEndpoint
import com.rustyrazorblade.easydblab.services.KitRef

/**
 * Checks, before `kit install` writes anything, that the target a kit-ref arg names provides what
 * the installing kit needs: the arg's `capability` and its `endpoints` list, matched by its
 * `endpoint-match` rule. The target is an installed kit, or a reserved datastore (`cassandra`,
 * `opensearch`) that the cluster provides.
 *
 * It is pure: [lookup] reads the target's `kit.yaml`, so the rules are tested without a
 * workspace. An arg with no capability and no endpoints never loads the target.
 */
class KitRefTargetValidator(
    private val lookup: (targetName: String) -> TargetLookup,
) {
    /** What [lookup] found for a target kit name. */
    sealed interface TargetLookup {
        /** The target is installed; [config] is its parsed `kit.yaml`. */
        data class Installed(
            val config: KitConfig,
        ) : TargetLookup

        /** The target has no `kit.yaml` at [expectedPath]. */
        data class NotInstalled(
            val expectedPath: String,
        ) : TargetLookup
    }

    /**
     * Fails when [targetName] does not provide what [kitRefArg] needs: its capability, and its
     * endpoint types under its match rule (every type for `all`, at least one for `any`). Every
     * missing type is named in one message.
     *
     * A reserved value ([KitRef.Reserved]) is never looked up: it serves exactly its
     * [KitRef.Reserved.endpointType] and has no capabilities, so an arg that needs one fails. An
     * installed target that has no `kit.yaml` fails.
     *
     * @throws IllegalStateException naming the target, what it lacks and [kitName]
     * @throws IllegalArgumentException when [targetName] is not a kit name or is a reserved name in another case
     */
    fun validate(
        kitName: String,
        kitRefArg: KitArgSpec,
        targetName: String,
    ) {
        if (kitRefArg.capability.isBlank() && kitRefArg.endpoints.isEmpty()) return

        val (subject, capabilities, declared) =
            when (val ref = KitRef.parse(targetName)) {
                is KitRef.Reserved ->
                    Triple(
                        "Reserved target '$targetName', which serves only a ${quoted(ref.endpointType)} endpoint,",
                        emptySet<String>(),
                        setOf(ref.endpointType),
                    )
                is KitRef.Installed -> {
                    val target =
                        when (val found = lookup(ref.name)) {
                            is TargetLookup.Installed -> found.config
                            is TargetLookup.NotInstalled ->
                                error("Target kit '$targetName' is not installed (expected ${found.expectedPath})")
                        }
                    Triple(
                        "Target kit '$targetName'",
                        target.capabilities.map { it.type }.toSet(),
                        target.endpoints.map { it.type }.toSet(),
                    )
                }
            }

        val capability = kitRefArg.capability
        check(capability.isBlank() || capability in capabilities) {
            "$subject does not have the '$capability' capability required by $kitName"
        }

        val required = kitRefArg.endpoints
        when (kitRefArg.endpointMatch) {
            KitArgSpec.EndpointMatch.ALL -> {
                val missing = required.filterNot { it in declared }.map(::quoted)
                check(missing.isEmpty()) {
                    "$subject does not have the ${describe(missing)} required by $kitName"
                }
            }
            KitArgSpec.EndpointMatch.ANY ->
                check(required.isEmpty() || required.any { it in declared }) {
                    "$subject has none of the endpoints (${required.joinToString(", ") { wireName(it) }}) " +
                        "required by $kitName ${kitRefArg.flag}"
                }
        }
    }

    private fun wireName(type: KitEndpoint.EndpointType): String = type.name.lowercase()

    private fun quoted(type: KitEndpoint.EndpointType): String = "'${wireName(type)}'"

    private fun describe(quotedTypes: List<String>): String =
        when (quotedTypes.size) {
            1 -> "${quotedTypes.single()} endpoint"
            else -> "${quotedTypes.dropLast(1).joinToString(", ")} and ${quotedTypes.last()} endpoints"
        }
}
