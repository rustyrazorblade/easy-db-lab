package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.configuration.Arch
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.providers.aws.DiscoveredInstance
import com.rustyrazorblade.easydblab.providers.aws.EBSConfig

/**
 * Specification for creating instances of a particular server type.
 *
 * This data class encapsulates the configuration needed to determine
 * how many instances of a given type need to be created, accounting
 * for any that already exist.
 *
 * @property serverType The type of server (Cassandra, Stress, Control)
 * @property configuredCount Number of instances configured in InitConfig
 * @property existingCount Number of instances that already exist
 * @property instanceType EC2 instance type (e.g., "m5.large")
 * @property ebsConfig Optional EBS configuration for attached storage
 * @property amiId AMI matching this group's own CPU architecture
 * @property newOrdinals The alias numbers of the instances to create, [neededCount] of them
 */
data class InstanceSpec(
    val serverType: ServerType,
    val configuredCount: Int,
    val existingCount: Int,
    val instanceType: String,
    val ebsConfig: EBSConfig?,
    val amiId: String,
    val newOrdinals: List<Int> = (existingCount until configuredCount).toList(),
) {
    /**
     * Number of additional instances needed to reach the configured count.
     * Will be 0 or negative if sufficient instances already exist.
     */
    val neededCount: Int get() = configuredCount - existingCount
}

/**
 * Factory for creating instance specifications from cluster configuration.
 *
 * This service encapsulates the logic for determining what EC2 instances
 * need to be created based on the InitConfig and existing infrastructure.
 */
interface InstanceSpecFactory {
    /**
     * Creates instance specifications for all server types.
     *
     * @param initConfig The cluster initialization configuration
     * @param existingInstances Map of existing instances by server type
     * @param dbHasInstanceStore Whether the database instance type has local instance store
     * @param amiByArch AMI id resolved for each distinct CPU architecture in the cluster
     * @return List of instance specifications for Cassandra, Stress, and Control nodes
     * @throws IllegalArgumentException if database instance type has no instance store and no EBS configured
     */
    fun createInstanceSpecs(
        initConfig: InitConfig,
        existingInstances: Map<ServerType, List<DiscoveredInstance>>,
        dbHasInstanceStore: Boolean,
        amiByArch: Map<Arch, String>,
    ): List<InstanceSpec>

    /**
     * Creates EBS configuration from init config parameters.
     *
     * @param initConfig The cluster initialization configuration
     * @return EBSConfig if EBS is configured (type != "NONE"), null otherwise
     */
    fun createEbsConfig(initConfig: InitConfig): EBSConfig?
}

/**
 * Default implementation of InstanceSpecFactory.
 */
class DefaultInstanceSpecFactory : InstanceSpecFactory {
    override fun createInstanceSpecs(
        initConfig: InitConfig,
        existingInstances: Map<ServerType, List<DiscoveredInstance>>,
        dbHasInstanceStore: Boolean,
        amiByArch: Map<Arch, String>,
    ): List<InstanceSpec> {
        val ebsConfig = createEbsConfig(initConfig)

        require(dbHasInstanceStore || ebsConfig != null) {
            "Instance type ${initConfig.instanceType} has no local instance store. " +
                "You must specify --ebs.type (e.g., --ebs.type gp3) to attach an EBS volume for data storage."
        }

        val existingCassandraCount = existingInstances[ServerType.Cassandra]?.size ?: 0
        val existingStressCount = existingInstances[ServerType.Stress]?.size ?: 0
        val existingControlCount = existingInstances[ServerType.Control]?.size ?: 0

        fun newOrdinals(
            serverType: ServerType,
            configuredCount: Int,
        ): List<Int> {
            val existing = existingInstances[serverType].orEmpty()
            return freeOrdinals(existing.mapNotNull { it.toClusterHost().ordinal() }.toSet(), configuredCount - existing.size)
        }

        // A group with no configured instances never launches, so it needs no image; only groups
        // that will launch require an AMI resolved for their architecture.
        fun amiFor(
            arch: String,
            configuredCount: Int,
        ): String {
            if (configuredCount <= 0) return ""
            val resolved = Arch.valueOf(arch)
            return amiByArch[resolved]
                ?: error("No AMI resolved for architecture $resolved")
        }

        return listOf(
            InstanceSpec(
                serverType = ServerType.Cassandra,
                configuredCount = initConfig.cassandraInstances,
                existingCount = existingCassandraCount,
                instanceType = initConfig.instanceType,
                ebsConfig = ebsConfig,
                amiId = amiFor(initConfig.dbArch, initConfig.cassandraInstances),
                newOrdinals = newOrdinals(ServerType.Cassandra, initConfig.cassandraInstances),
            ),
            InstanceSpec(
                serverType = ServerType.Stress,
                configuredCount = initConfig.stressInstances,
                existingCount = existingStressCount,
                instanceType = initConfig.stressInstanceType,
                ebsConfig = null,
                amiId = amiFor(initConfig.appArch, initConfig.stressInstances),
                newOrdinals = newOrdinals(ServerType.Stress, initConfig.stressInstances),
            ),
            InstanceSpec(
                serverType = ServerType.Control,
                configuredCount = initConfig.controlInstances,
                existingCount = existingControlCount,
                instanceType = initConfig.controlInstanceType,
                ebsConfig = null,
                amiId = amiFor(initConfig.controlArch, initConfig.controlInstances),
                newOrdinals = newOrdinals(ServerType.Control, initConfig.controlInstances),
            ),
        )
    }

    override fun createEbsConfig(initConfig: InitConfig): EBSConfig? =
        if (initConfig.ebsType != "NONE") {
            EBSConfig(
                volumeType = initConfig.ebsType.lowercase(),
                volumeSize = initConfig.ebsSize,
                iops = if (initConfig.ebsIops > 0) initConfig.ebsIops else null,
                throughput = if (initConfig.ebsThroughput > 0) initConfig.ebsThroughput else null,
            )
        } else {
            null
        }
}

/**
 * The [count] lowest alias numbers not in [taken]. A host that replaces a lost one takes the lost
 * host's number, so its node ordinal, its PVs and its AZ match the lost host's. None when
 * [count] is 0 or less.
 */
internal fun freeOrdinals(
    taken: Set<Int>,
    count: Int,
): List<Int> =
    generateSequence(0) { it + 1 }
        .filterNot { it in taken }
        .take(count.coerceAtLeast(0))
        .toList()
