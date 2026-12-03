package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.providers.aws.CreatedInstance
import com.rustyrazorblade.easydblab.providers.aws.DiscoveredInstance
import com.rustyrazorblade.easydblab.providers.aws.EBSConfig
import com.rustyrazorblade.easydblab.providers.aws.InstanceCreationConfig
import com.rustyrazorblade.easydblab.providers.aws.InstanceDetails
import com.rustyrazorblade.easydblab.providers.aws.InstanceId
import com.rustyrazorblade.easydblab.providers.aws.SubnetId
import com.rustyrazorblade.easydblab.providers.aws.withAwsRetry
import com.rustyrazorblade.easydblab.providers.aws.withEc2InstanceRetry
import io.github.oshai.kotlinlogging.KotlinLogging
import software.amazon.awssdk.services.ec2.Ec2Client
import software.amazon.awssdk.services.ec2.model.BlockDeviceMapping
import software.amazon.awssdk.services.ec2.model.DescribeInstanceTypesRequest
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest
import software.amazon.awssdk.services.ec2.model.EbsBlockDevice
import software.amazon.awssdk.services.ec2.model.Filter
import software.amazon.awssdk.services.ec2.model.HttpTokensState
import software.amazon.awssdk.services.ec2.model.IamInstanceProfileSpecification
import software.amazon.awssdk.services.ec2.model.InstanceMetadataOptionsRequest
import software.amazon.awssdk.services.ec2.model.InstanceStateName
import software.amazon.awssdk.services.ec2.model.ResourceType
import software.amazon.awssdk.services.ec2.model.RunInstancesRequest
import software.amazon.awssdk.services.ec2.model.Tag
import software.amazon.awssdk.services.ec2.model.TagSpecification
import software.amazon.awssdk.services.ec2.model.VolumeType
import software.amazon.awssdk.services.ec2.waiters.Ec2Waiter
import java.time.Duration

/**
 * Capabilities of an EC2 instance type derived from a single `DescribeInstanceTypes` query.
 *
 * Consolidates the two facts the tool needs about an instance type — whether it has local instance
 * store, and which CPU architectures it supports — so both are obtained from one API call.
 *
 * @property hasInstanceStore true if the instance type has local (NVMe) instance store volumes
 * @property supportedArchitectures EC2 `SupportedArchitectures` strings (e.g. `["x86_64"]`)
 */
data class InstanceTypeCapabilities(
    val hasInstanceStore: Boolean,
    val supportedArchitectures: List<String>,
)

/**
 * Service for creating and managing EC2 instances.
 *
 * This service handles the creation of EC2 instances for Cassandra, Stress, and Control nodes.
 * It places each instance in the subnet of its ordinal, round robin over the AZs, and supports
 * optional EBS volume configuration.
 */
class EC2InstanceService(
    private val ec2Client: Ec2Client,
    private val eventBus: EventBus,
    private val region: String,
    private val pollInterval: Duration = Duration.ofMillis(POLL_INTERVAL_MS),
) {
    companion object {
        private val log = KotlinLogging.logger {}

        /** Default timeout for waiting on instances to reach running state (10 minutes) */
        const val DEFAULT_RUNNING_TIMEOUT_MS = 10 * 60 * 1000L

        /** Default timeout for waiting on instance status checks (10 minutes) */
        const val DEFAULT_STATUS_CHECK_TIMEOUT_MINUTES = 10

        /** Polling interval for checking instance state */
        const val POLL_INTERVAL_MS = 5000L

        /**
         * Page size for `DescribeInstanceTypes`. The API applies the instance-type filter per page,
         * so a larger page reduces the number of round-trips needed to reach the matching type.
         */
        const val INSTANCE_TYPES_PAGE_SIZE = 100
    }

    /**
     * Creates EC2 instances for a cluster based on the provided configuration.
     *
     * Each instance is named by its ordinal (`db1`). It goes in the subnet of its ordinal, round
     * robin over the AZs, so a host that replaces a lost one lands in the lost host's AZ. A
     * [InstanceCreationConfig.placementSubnetId] overrides that for every instance.
     *
     * @param config Instance creation configuration
     * @return List of created instances with their details
     */
    fun createInstances(config: InstanceCreationConfig): List<CreatedInstance> {
        val count = config.ordinals.size
        log.info {
            "Creating $count ${config.serverType} instances of type ${config.instanceType}"
        }
        eventBus.emit(Event.Ec2.InstancesCreating(count, config.serverType.serverType))

        val instances =
            config.ordinals.map { ordinal ->
                val subnetId = config.placementSubnetId ?: config.subnetIds[ordinal % config.subnetIds.size]
                val alias = "${config.serverType.serverType}$ordinal"
                createSingleInstance(config, subnetId, alias).also { instance ->
                    log.info { "Created instance ${instance.instanceId} ($alias) in subnet $subnetId" }
                }
            }

        eventBus.emit(Event.Ec2.InstancesCreated(instances.size, config.serverType.serverType))

        return instances
    }

    /**
     * Creates a single EC2 instance.
     */
    private fun createSingleInstance(
        config: InstanceCreationConfig,
        subnetId: SubnetId,
        alias: String,
    ): CreatedInstance {
        val tagSpecs = buildTagSpecifications(config, alias)
        val blockDeviceMappings = buildBlockDeviceMappings(config.ebsConfig)

        val requestBuilder =
            RunInstancesRequest
                .builder()
                .imageId(config.amiId)
                .instanceType(config.instanceType)
                .minCount(1)
                .maxCount(1)
                .keyName(config.keyName)
                .securityGroupIds(config.securityGroupId)
                .subnetId(subnetId)
                .iamInstanceProfile(
                    IamInstanceProfileSpecification
                        .builder()
                        .name(config.iamInstanceProfile)
                        .build(),
                ).tagSpecifications(tagSpecs)

        if (blockDeviceMappings.isNotEmpty()) {
            requestBuilder.blockDeviceMappings(blockDeviceMappings)
        }

        // All node types need hop limit of 2 so containers (K3s pods) can access IMDS.
        // In particular the non-hostNetwork cilium-operator pod may schedule on a db/app
        // node and must reach IMDS to obtain credentials for ENI allocation.
        requestBuilder.metadataOptions(
            InstanceMetadataOptionsRequest
                .builder()
                .httpTokens(HttpTokensState.REQUIRED)
                .httpPutResponseHopLimit(2)
                .httpEndpoint("enabled")
                .build(),
        )

        val request = requestBuilder.build()

        val response = withAwsRetry("run-instance-$alias") { ec2Client.runInstances(request) }
        val instance = response.instances().first()

        return CreatedInstance(
            instanceId = instance.instanceId(),
            publicIp = instance.publicIpAddress() ?: "",
            privateIp = instance.privateIpAddress() ?: "",
            alias = alias,
            availabilityZone = instance.placement().availabilityZone(),
            serverType = config.serverType,
        )
    }

    /**
     * Builds the tag specifications for the instance and the volumes launched with it. The volumes
     * carry the instance's tags, so YACE finds a cluster's EBS volumes by `ClusterId` as it finds
     * its instances.
     */
    private fun buildTagSpecifications(
        config: InstanceCreationConfig,
        alias: String,
    ): List<TagSpecification> {
        val allTags =
            config.tags +
                mapOf(
                    "Name" to alias,
                    "Cluster" to config.clusterName,
                    "ServerType" to config.serverType.serverType,
                )

        val tags =
            allTags.map { (key, value) ->
                Tag
                    .builder()
                    .key(key)
                    .value(value)
                    .build()
            }

        return listOf(ResourceType.INSTANCE, ResourceType.VOLUME).map { type ->
            TagSpecification
                .builder()
                .resourceType(type)
                .tags(tags)
                .build()
        }
    }

    /**
     * Builds block device mappings for EBS volumes.
     */
    private fun buildBlockDeviceMappings(ebsConfig: EBSConfig?): List<BlockDeviceMapping> {
        if (ebsConfig == null) {
            return emptyList()
        }

        val ebsBuilder =
            EbsBlockDevice
                .builder()
                .volumeSize(ebsConfig.volumeSize)
                .volumeType(VolumeType.fromValue(ebsConfig.volumeType))
                .deleteOnTermination(true)

        // Add IOPS for gp3, io1, io2
        if (ebsConfig.iops != null && ebsConfig.volumeType in listOf("gp3", "io1", "io2")) {
            ebsBuilder.iops(ebsConfig.iops)
        }

        // Add throughput for gp3
        if (ebsConfig.throughput != null && ebsConfig.volumeType == "gp3") {
            ebsBuilder.throughput(ebsConfig.throughput)
        }

        return listOf(
            BlockDeviceMapping
                .builder()
                .deviceName(ebsConfig.deviceName)
                .ebs(ebsBuilder.build())
                .build(),
        )
    }

    /**
     * Waits for instances to reach the running state and have public IPs assigned.
     *
     * @param instanceIds List of instance IDs to wait for
     * @param timeoutMs Maximum time to wait in milliseconds
     * @return Updated list of instances with their public IPs
     */
    fun waitForInstancesRunning(
        instanceIds: List<InstanceId>,
        timeoutMs: Long = DEFAULT_RUNNING_TIMEOUT_MS,
    ): List<InstanceDetails> {
        if (instanceIds.isEmpty()) {
            return emptyList()
        }

        log.info { "Waiting for ${instanceIds.size} instances to reach running state..." }
        eventBus.emit(Event.Ec2.InstancesStartWaiting)

        val startTime = System.currentTimeMillis()

        while (System.currentTimeMillis() - startTime < timeoutMs) {
            val details = describeInstances(instanceIds)

            val allRunningWithPublicIp =
                details.all { instance ->
                    instance.state == InstanceStateName.RUNNING.toString() &&
                        !instance.publicIp.isNullOrEmpty()
                }

            if (allRunningWithPublicIp) {
                log.info { "All instances running with public IPs" }
                eventBus.emit(Event.Ec2.InstancesRunning)
                return details
            }

            val running = details.count { it.state == InstanceStateName.RUNNING.toString() }
            val withPublicIp = details.count { !it.publicIp.isNullOrEmpty() }
            log.debug {
                "Waiting: $running/${details.size} running, $withPublicIp/${details.size} with public IP"
            }

            Thread.sleep(pollInterval.toMillis())
        }

        error("Timeout waiting for instances to reach running state after ${timeoutMs}ms")
    }

    /**
     * Waits for instance status checks to pass (both system and instance reachability).
     *
     * This ensures the OS has fully booted and networking is configured before attempting SSH.
     * The EC2 "running" state only indicates the instance has launched, not that the OS is ready.
     * Instance status checks verify:
     * - System status: AWS infrastructure (network, host, power) is healthy
     * - Instance status: OS has booted, networking is configured, instance is reachable
     *
     * @param instanceIds List of instance IDs to wait for
     * @param timeoutMinutes Maximum time to wait in minutes (default 10)
     */
    fun waitForInstanceStatusOk(
        instanceIds: List<InstanceId>,
        timeoutMinutes: Int = DEFAULT_STATUS_CHECK_TIMEOUT_MINUTES,
    ) {
        if (instanceIds.isEmpty()) {
            return
        }

        log.info { "Waiting for instance status checks on ${instanceIds.size} instances..." }
        eventBus.emit(Event.Ec2.StatusCheckWaiting)

        val waiter =
            Ec2Waiter
                .builder()
                .client(ec2Client)
                .overrideConfiguration { config ->
                    config.waitTimeout(Duration.ofMinutes(timeoutMinutes.toLong()))
                }.build()

        val request =
            software.amazon.awssdk.services.ec2.model.DescribeInstanceStatusRequest
                .builder()
                .instanceIds(instanceIds)
                .build()

        waiter.use { w ->
            w.waitUntilInstanceStatusOk(request)
        }

        log.info { "Instance status checks passed for all ${instanceIds.size} instances" }
        eventBus.emit(Event.Ec2.StatusCheckPassed)
    }

    /**
     * Describes instances by their IDs.
     *
     * @param instanceIds List of instance IDs to describe
     * @return List of instance details
     */
    fun describeInstances(instanceIds: List<InstanceId>): List<InstanceDetails> {
        if (instanceIds.isEmpty()) {
            return emptyList()
        }

        val request =
            DescribeInstancesRequest
                .builder()
                .instanceIds(instanceIds)
                .build()

        val reservations =
            withEc2InstanceRetry("describe-instances") {
                ec2Client.describeInstances(request).reservations()
            }

        return reservations.flatMap { reservation ->
            reservation.instances().map { instance ->
                InstanceDetails(
                    instanceId = instance.instanceId(),
                    state = instance.state().name().toString(),
                    publicIp = instance.publicIpAddress(),
                    privateIp = instance.privateIpAddress(),
                    availabilityZone = instance.placement().availabilityZone(),
                    instanceType = instance.instanceType()?.toString(),
                )
            }
        }
    }

    /**
     * Updates created instances with their final public IPs after they reach running state.
     *
     * @param instances List of created instances to update
     * @return Updated list of instances with public IPs
     */
    fun updateInstanceIps(instances: List<CreatedInstance>): List<CreatedInstance> {
        if (instances.isEmpty()) {
            return emptyList()
        }

        val details = describeInstances(instances.map { it.instanceId })
        val detailsMap = details.associateBy { it.instanceId }

        return instances.map { instance ->
            val detail = detailsMap[instance.instanceId]
            if (detail != null) {
                instance.copy(
                    publicIp = detail.publicIp ?: instance.publicIp,
                    privateIp = detail.privateIp ?: instance.privateIp,
                )
            } else {
                instance
            }
        }
    }

    /**
     * Queries the capabilities of an EC2 instance type in one `DescribeInstanceTypes` call.
     *
     * The instance type is passed as an `instance-type` filter carrying the raw string, never
     * routed through the SDK's fixed `InstanceType` enum. Instance-type support therefore does not
     * depend on the installed SDK version — any valid EC2 instance type is accepted, including a
     * type newer than the SDK (closes #783; previously such types failed with a `[null]` error).
     *
     * The call reports both whether the type has local instance store and its supported CPU
     * architectures, so both facts are obtained from the same query.
     *
     * `DescribeInstanceTypes` applies the instance-type filter **per page**, so a matching type can
     * sit behind an empty page that still carries a `nextToken`. This follows `nextToken` across
     * pages and only reports "not found" once every page is exhausted with no match — reading only
     * the first page would misreport a common type (e.g. `i4i.xlarge`) as unknown.
     *
     * @param instanceType EC2 instance type (e.g., "i3.xlarge", "c5.2xlarge")
     * @return the instance type's capabilities
     * @throws IllegalStateException if the type is unknown in the region (no match across all pages)
     */
    fun describeInstanceType(instanceType: String): InstanceTypeCapabilities {
        var nextToken: String? = null
        do {
            val request =
                DescribeInstanceTypesRequest
                    .builder()
                    .filters(
                        Filter
                            .builder()
                            .name("instance-type")
                            .values(instanceType)
                            .build(),
                    ).maxResults(INSTANCE_TYPES_PAGE_SIZE)
                    .nextToken(nextToken)
                    .build()

            val response =
                withAwsRetry("describe-instance-type-$instanceType") {
                    ec2Client.describeInstanceTypes(request)
                }

            val typeInfo = response.instanceTypes().firstOrNull()
            if (typeInfo != null) {
                return InstanceTypeCapabilities(
                    hasInstanceStore = typeInfo.instanceStorageSupported() == true,
                    supportedArchitectures =
                        typeInfo.processorInfo()?.supportedArchitecturesAsStrings().orEmpty(),
                )
            }
            nextToken = response.nextToken()
        } while (!nextToken.isNullOrEmpty())

        error("Instance type '$instanceType' not found in region $region")
    }

    /**
     * Finds all running instances belonging to a cluster by ClusterId tag.
     *
     * Used to discover existing infrastructure before creating new instances,
     * enabling idempotent `up` operations and future cluster expansion.
     *
     * @param clusterId The ClusterId tag value (UUID)
     * @return Map of ServerType to list of discovered instances (running only)
     */
    fun findInstancesByClusterId(clusterId: String): Map<ServerType, List<DiscoveredInstance>> {
        log.info { "Discovering instances for cluster: $clusterId" }

        val request =
            DescribeInstancesRequest
                .builder()
                .filters(
                    Filter
                        .builder()
                        .name("tag:ClusterId")
                        .values(clusterId)
                        .build(),
                    Filter
                        .builder()
                        .name("instance-state-name")
                        .values(InstanceStateName.RUNNING.toString())
                        .build(),
                ).build()

        val reservations =
            withAwsRetry("describe-instances-by-cluster") {
                ec2Client.describeInstances(request).reservations()
            }

        val discoveredInstances =
            reservations.flatMap { reservation ->
                reservation.instances().mapNotNull { instance ->
                    val tags = instance.tags().associate { it.key() to it.value() }

                    val serverTypeStr = tags["ServerType"]
                    val alias = tags["Name"]

                    if (serverTypeStr == null || alias == null) {
                        log.warn {
                            "Instance ${instance.instanceId()} missing required tags (ServerType=$serverTypeStr, Name=$alias)"
                        }
                        return@mapNotNull null
                    }

                    val serverType =
                        ServerType.entries.find { it.serverType == serverTypeStr }
                            ?: run {
                                log.warn { "Unknown ServerType: $serverTypeStr for instance ${instance.instanceId()}" }
                                return@mapNotNull null
                            }

                    DiscoveredInstance(
                        instanceId = instance.instanceId(),
                        publicIp = instance.publicIpAddress(),
                        privateIp = instance.privateIpAddress(),
                        alias = alias,
                        availabilityZone = instance.placement().availabilityZone(),
                        serverType = serverType,
                        state = instance.state().name().toString(),
                    )
                }
            }

        val result = discoveredInstances.groupBy { it.serverType }

        log.info { "Discovered ${discoveredInstances.size} running instances for cluster $clusterId" }
        result.forEach { (serverType, instances) ->
            log.debug { "  $serverType: ${instances.size} instances" }
        }

        return result
    }
}
