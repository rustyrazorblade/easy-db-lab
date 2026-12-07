package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.network.CidrBlock
import com.rustyrazorblade.easydblab.providers.aws.AwsTimeoutException
import com.rustyrazorblade.easydblab.providers.aws.ClusterVpcResources
import com.rustyrazorblade.easydblab.providers.aws.DiscoveredResources
import com.rustyrazorblade.easydblab.providers.aws.InfrastructureConfig
import com.rustyrazorblade.easydblab.providers.aws.IngressAuthorization
import com.rustyrazorblade.easydblab.providers.aws.TeardownResult
import com.rustyrazorblade.easydblab.providers.aws.VpcId
import com.rustyrazorblade.easydblab.providers.aws.VpcInfrastructure
import com.rustyrazorblade.easydblab.providers.aws.VpcNetworkingConfig
import com.rustyrazorblade.easydblab.providers.aws.VpcOwnership
import com.rustyrazorblade.easydblab.providers.aws.VpcService
import io.github.oshai.kotlinlogging.KotlinLogging
import software.amazon.awssdk.core.exception.SdkException
import java.util.concurrent.CompletableFuture

/**
 * Service for managing AWS VPC infrastructure lifecycle.
 *
 * This service orchestrates both the creation and teardown of VPC infrastructure
 * for Packer AMI builds and cluster deployments. It uses the generic VpcService
 * to create and manage the required AWS resources.
 *
 * ## Infrastructure Creation
 *
 * The infrastructure created includes:
 * - VPC with configurable CIDR
 * - One or more public subnets (optionally in specific availability zones)
 * - Internet gateway for external connectivity
 * - Security group with configurable ingress rules
 * - Route table with default route to internet gateway
 *
 * ## Teardown Phases
 *
 * **Phase 1 (Parallel):** Long-running resource terminations run concurrently:
 * - EMR Clusters, OpenSearch domains, EC2 instances, NAT gateways
 *
 * **Phase 2 (ENI Wait):** Wait for lingering network interfaces to clear.
 * After Phase 1 resources are deleted, their ENIs may take time to detach.
 *
 * **Phase 3 (Sequential):** Fast VPC networking cleanup:
 * - Security groups (revoke rules, then delete)
 * - Route tables, subnets, internet gateway, VPC
 *
 * All resources carry the marker tags ([Constants.Vpc.MARKER_TAGS]); the IAM policies match on the legacy one.
 */
@Suppress("TooManyFunctions")
class AwsInfrastructureService(
    private val vpcService: VpcService,
    private val emrService: EMRService,
    private val openSearchService: OpenSearchService,
    private val eventBus: EventBus,
) {
    companion object {
        private val log = KotlinLogging.logger {}
    }

    // ==================== Infrastructure Creation ====================

    /**
     * Ensures all required infrastructure exists and returns the details.
     *
     * This operation is idempotent - it will find existing resources or create
     * them if they don't exist. All resources are tagged according to the config.
     *
     * @param config Configuration describing the infrastructure to create
     * @return VpcInfrastructure containing the IDs of all created/found resources
     */
    fun ensureInfrastructure(config: InfrastructureConfig): VpcInfrastructure {
        log.info { "Ensuring infrastructure exists for: ${config.vpcName}" }
        eventBus.emit(Event.Infra.InfrastructureEnsuring(config.vpcName))

        // Create VPC
        val vpcId = vpcService.createVpc(config.vpcName, config.vpcCidr, config.tags)

        // Create or find internet gateway
        val igwId = vpcService.findOrCreateInternetGateway(vpcId, config.internetGatewayName, config.tags)

        // Create or find subnets
        val subnetIds =
            config.subnets.map { subnetConfig ->
                val subnetId =
                    vpcService.findOrCreateSubnet(
                        vpcId,
                        subnetConfig.name,
                        subnetConfig.cidr,
                        config.tags,
                        subnetConfig.availabilityZone,
                    )
                // Ensure routing is configured for each subnet
                vpcService.ensureRouteTable(vpcId, subnetId, igwId, config.tags)
                subnetId
            }

        // Create or find security group
        val sgId =
            vpcService.findOrCreateSecurityGroup(
                vpcId,
                config.securityGroupName,
                config.securityGroupDescription,
                config.tags,
            )

        // Configure all security group rules
        config.securityGroupRules.forEach { rule ->
            authorizeIngress(
                sgId,
                rule.fromPort,
                rule.toPort,
                rule.cidr,
                rule.protocol,
            )
        }

        val infrastructure = VpcInfrastructure(vpcId, subnetIds, sgId, igwId)

        log.info {
            "Infrastructure ready: VPC=$vpcId, Subnets=${subnetIds.size}, SG=$sgId, IGW=$igwId"
        }
        eventBus.emit(Event.Infra.InfrastructureReady(config.vpcName))

        return infrastructure
    }

    /**
     * Ensures Packer AMI build infrastructure exists.
     *
     * This method reuses an existing Packer VPC if one exists, or creates
     * new infrastructure if not. This prevents duplicate VPCs from being
     * created on repeated Packer builds.
     *
     * @param sshPort SSH port to allow access on
     * @param sshCidr CIDR allowed to SSH in (the developer's public IP /32)
     * @return VpcInfrastructure containing the IDs of all created/found resources
     */
    fun ensurePackerInfrastructure(
        sshPort: Int,
        sshCidr: String,
    ): VpcInfrastructure = ensureReusableInfrastructure(InfrastructureConfig.forPacker(sshPort, sshCidr))

    /**
     * Ensures the single-subnet infrastructure [config] names exists, reusing its VPC when one
     * with that name exists. The packer VPC is kept this way. A reused VPC and the resources
     * found in it are given [InfrastructureConfig.tags] again, so they gain any tag added since
     * they were created; their other tags stay.
     *
     * @return VpcInfrastructure containing the IDs of all created/found resources
     */
    fun ensureReusableInfrastructure(config: InfrastructureConfig): VpcInfrastructure {
        // Check for an existing VPC first
        val existingVpcId = vpcService.findVpcByName(config.vpcName)
        if (existingVpcId != null) {
            log.info { "Reusing existing VPC: ${config.vpcName} ($existingVpcId)" }
            eventBus.emit(Event.Infra.VpcUsing(config.vpcName))

            // Find or create remaining resources in existing VPC
            val igwId = vpcService.findOrCreateInternetGateway(existingVpcId, config.internetGatewayName, config.tags)
            val subnetConfig = config.subnets.first()
            val subnetId =
                vpcService.findOrCreateSubnet(
                    existingVpcId,
                    subnetConfig.name,
                    subnetConfig.cidr,
                    config.tags,
                    subnetConfig.availabilityZone,
                )
            vpcService.ensureRouteTable(existingVpcId, subnetId, igwId, config.tags)
            val sgId =
                vpcService.findOrCreateSecurityGroup(
                    existingVpcId,
                    config.securityGroupName,
                    config.securityGroupDescription,
                    config.tags,
                )
            config.securityGroupRules.forEach { rule ->
                authorizeIngress(sgId, rule.fromPort, rule.toPort, rule.cidr, rule.protocol)
            }
            // The found resources may predate a tag in config.tags (the easy_db_lab marker); the
            // route table was tagged by ensureRouteTable.
            vpcService.addTags(listOf(existingVpcId, igwId, subnetId, sgId), config.tags)

            eventBus.emit(Event.Infra.InfrastructureReady(config.vpcName))
            return VpcInfrastructure(existingVpcId, listOf(subnetId), sgId, igwId)
        }

        // No existing VPC, create everything
        return ensureInfrastructure(config)
    }

    /**
     * Ensures cluster infrastructure exists.
     *
     * This is a convenience method that creates infrastructure using the
     * cluster-specific configuration with multiple availability zones.
     *
     * @param clusterName Name of the cluster
     * @param availabilityZones List of availability zones to create subnets in
     * @param sshCidrs CIDRs allowed to SSH into the cluster
     * @param sshPort SSH port to allow access on
     * @return VpcInfrastructure containing the IDs of all created/found resources
     */
    fun ensureClusterInfrastructure(
        clusterName: String,
        availabilityZones: List<String>,
        sshCidrs: List<String>,
        sshPort: Int,
    ): VpcInfrastructure {
        val config = InfrastructureConfig.forCluster(clusterName, availabilityZones, sshCidrs, sshPort)
        return ensureInfrastructure(config)
    }

    /**
     * Sets up networking within an existing VPC for cluster deployment.
     *
     * This method is used when the VPC already exists and we need to create:
     * - Subnets in each availability zone
     * - Internet gateway for external connectivity
     * - Route tables for each subnet
     * - Security group with SSH access and VPC internal traffic rules
     *
     * @param config VPC networking configuration
     * @param externalIpProvider Function to get external IP (used when isOpen is false)
     * @return VpcInfrastructure with subnet IDs, security group ID, and IGW ID
     */
    fun setupVpcNetworking(
        config: VpcNetworkingConfig,
        externalIpProvider: () -> String,
    ): VpcInfrastructure {
        log.info { "Setting up VPC networking for cluster: ${config.clusterName}" }
        eventBus.emit(Event.Infra.VpcNetworkingSetup(config.clusterName))

        val baseTags = config.tags + Constants.Vpc.MARKER_TAGS + (Constants.Vpc.CLUSTER_ID_TAG_KEY to config.clusterId)
        val cidrBlock = CidrBlock(config.vpcCidr)

        // Construct full availability zone names
        val fullAzNames = config.availabilityZones.map { config.region + it }

        // Create subnets in each AZ using the configured CIDR
        val subnetIds =
            fullAzNames.mapIndexed { index, az ->
                vpcService.findOrCreateSubnet(
                    vpcId = config.vpcId,
                    name = "${config.clusterName}-subnet-$index",
                    cidr = cidrBlock.subnetCidr(index),
                    tags = baseTags,
                    availabilityZone = az,
                )
            }

        // Create internet gateway
        val igwId =
            vpcService.findOrCreateInternetGateway(
                vpcId = config.vpcId,
                name = "${config.clusterName}-igw",
                tags = baseTags,
            )

        // Ensure route tables are configured for each subnet
        subnetIds.forEach { subnetId ->
            vpcService.ensureRouteTable(config.vpcId, subnetId, igwId, baseTags)
        }

        // Create security group
        val securityGroupId =
            vpcService.findOrCreateSecurityGroup(
                vpcId = config.vpcId,
                name = "${config.clusterName}-sg",
                description = "Security group for easy-db-lab cluster ${config.clusterName}",
                tags = baseTags,
            )

        // Configure SSH access - either from anywhere or from the user's external IP
        val sshCidr = if (config.isOpen) "0.0.0.0/0" else "${externalIpProvider()}/32"
        authorizeClusterRules(securityGroupId, sshCidr, config.vpcCidr)

        val infrastructure = VpcInfrastructure(config.vpcId, subnetIds, securityGroupId, igwId)

        log.info {
            "VPC networking ready: Subnets=${subnetIds.size}, SG=$securityGroupId, IGW=$igwId"
        }
        eventBus.emit(Event.Infra.VpcNetworkingReady(config.clusterName))

        return infrastructure
    }

    /** The cluster security group's rules: SSH from [sshCidr], and all traffic from within the VPC. */
    private fun authorizeClusterRules(
        securityGroupId: String,
        sshCidr: String,
        vpcCidr: String,
    ) {
        authorizeIngress(securityGroupId, Constants.Network.SSH_PORT, Constants.Network.SSH_PORT, sshCidr)

        // Allow all traffic within the VPC (for Cassandra communication) - both TCP and UDP
        authorizeIngress(securityGroupId, Constants.Network.MIN_PORT, Constants.Network.MAX_PORT, vpcCidr, "tcp")
        authorizeIngress(securityGroupId, Constants.Network.MIN_PORT, Constants.Network.MAX_PORT, vpcCidr, "udp")
        // ICMP (all types/codes) within the VPC: ping between nodes and pods, and Cilium's
        // health checker, which probes every node with ICMP echo.
        authorizeIngress(
            securityGroupId,
            Constants.Network.ALL_ICMP_TYPES,
            Constants.Network.ALL_ICMP_TYPES,
            vpcCidr,
            Constants.Network.ICMP_PROTOCOL,
        )
    }

    /**
     * Adds one ingress rule and reports it once, only when it was added. The provider emits no
     * event, so `ingress allow` can report its own rules with its own events.
     */
    private fun authorizeIngress(
        securityGroupId: String,
        fromPort: Int,
        toPort: Int,
        cidr: String,
        protocol: String = "tcp",
    ) {
        when (vpcService.authorizeSecurityGroupIngress(securityGroupId, fromPort, toPort, cidr, protocol)) {
            IngressAuthorization.ADDED ->
                eventBus.emit(Event.Infra.SecurityGroupRuleConfigured(describeIngressPorts(fromPort, toPort, protocol)))
            IngressAuthorization.ALREADY_PRESENT -> Unit
        }
    }

    // ==================== Infrastructure Teardown ====================

    /**
     * Discovers all resources in a VPC that will be deleted during teardown.
     *
     * @param vpcId The VPC ID to discover resources in
     * @return DiscoveredResources containing all resources found in the VPC
     */
    fun discoverResources(vpcId: VpcId): DiscoveredResources {
        log.info { "Discovering resources in VPC: $vpcId" }
        eventBus.emit(Event.Infra.ResourceDiscovering(vpcId))

        val vpcName = vpcService.getVpcName(vpcId)
        val instanceIds = vpcService.findInstancesInVpc(vpcId)
        val subnetIds = vpcService.findSubnetsInVpc(vpcId)
        val securityGroupIds = vpcService.findSecurityGroupsInVpc(vpcId)
        val natGatewayIds = vpcService.findNatGatewaysInVpc(vpcId)
        val internetGatewayId = vpcService.findInternetGatewayByVpc(vpcId)
        val routeTableIds = vpcService.findRouteTablesInVpc(vpcId)
        val emrClusterIds = emrService.findClustersInVpc(vpcId, subnetIds)
        val openSearchDomainNames = openSearchService.findDomainsInVpc(subnetIds)

        return DiscoveredResources(
            vpcId = vpcId,
            vpcName = vpcName,
            instanceIds = instanceIds,
            emrClusterIds = emrClusterIds,
            openSearchDomainNames = openSearchDomainNames,
            securityGroupIds = securityGroupIds,
            subnetIds = subnetIds,
            internetGatewayId = internetGatewayId,
            natGatewayIds = natGatewayIds,
            routeTableIds = routeTableIds,
        )
    }

    /**
     * Tears down a specific VPC and all its resources.
     *
     * @param vpcId The VPC ID to tear down
     * @param dryRun If true, only discover and report resources without deleting
     * @return TeardownResult with information about deleted resources or errors
     */
    fun teardownVpc(
        vpcId: VpcId,
        dryRun: Boolean = false,
    ): TeardownResult {
        log.info { "Starting teardown of VPC: $vpcId (dryRun=$dryRun)" }

        val resources = discoverResources(vpcId)

        if (dryRun) {
            return TeardownResult.success(resources)
        }

        return executeVpcTeardown(resources)
    }

    /**
     * Tears down [vpcId] when no cluster state says whether easy-db-lab created it.
     *
     * The VPC's own tags decide ([VpcOwnership]). A VPC easy-db-lab tagged is torn down whole, as
     * [teardownVpc] does. Any other VPC is the user's: discovery is by ClusterId tag, never by VPC
     * membership, the VPC is kept, and [Event.Infra.VpcKept] says so.
     *
     * @param vpcId The VPC named on the command line
     * @param dryRun If true, only discover and report resources without deleting
     */
    fun teardownVpcByTags(
        vpcId: VpcId,
        dryRun: Boolean = false,
    ): TeardownResult {
        if (VpcOwnership.createdByEasyDbLab(vpcService.getVpcTags(vpcId))) {
            return teardownVpc(vpcId, dryRun)
        }

        log.info { "VPC $vpcId carries no easy-db-lab tags; removing only its tagged resources (dryRun=$dryRun)" }
        eventBus.emit(Event.Infra.ResourceDiscovering(vpcId))
        // The preview already names the VPC as kept; the real run reports it once, before removing anything.
        if (!dryRun) eventBus.emit(Event.Infra.VpcKept(vpcId))
        return teardownOwned(vpcId, vpcService.findEasyDbLabResourcesInVpc(vpcId), dryRun)
    }

    /** Tears down [owned] inside a VPC that is kept: only what is listed goes, never the VPC. */
    private fun teardownOwned(
        vpcId: VpcId,
        owned: ClusterVpcResources,
        dryRun: Boolean,
    ): TeardownResult {
        val resources =
            DiscoveredResources(
                vpcId = vpcId,
                vpcName = vpcService.getVpcName(vpcId),
                instanceIds = owned.instanceIds,
                emrClusterIds = emrService.findClustersInVpc(vpcId, owned.subnetIds),
                openSearchDomainNames = openSearchService.findDomainsInVpc(owned.subnetIds),
                securityGroupIds = owned.securityGroupIds,
                subnetIds = owned.subnetIds,
                internetGatewayId = owned.internetGatewayId,
                routeTableIds = owned.routeTableIds,
                ownsVpc = false,
            )

        return if (dryRun) TeardownResult.success(resources) else executeVpcTeardown(resources)
    }

    /**
     * Tears down one cluster inside a VPC the user supplied with `init --vpc`.
     *
     * The VPC is the user's, and other clusters or the user's own resources may share it, so
     * discovery is by the cluster's `ClusterId` tag, never by VPC membership, and the VPC itself
     * is never deleted. EMR clusters and OpenSearch domains are found through the cluster's own
     * subnets only.
     *
     * @param vpcId The user-supplied VPC
     * @param clusterId The `ClusterId` tag value of the cluster being torn down
     * @param dryRun If true, only discover and report resources without deleting
     */
    fun teardownClusterInSuppliedVpc(
        vpcId: VpcId,
        clusterId: String,
        dryRun: Boolean = false,
    ): TeardownResult {
        log.info { "Starting teardown of cluster $clusterId in supplied VPC: $vpcId (dryRun=$dryRun)" }
        eventBus.emit(Event.Infra.ResourceDiscovering(vpcId))

        return teardownOwned(vpcId, vpcService.findClusterResourcesInVpc(vpcId, clusterId), dryRun)
    }

    /**
     * Tears down all VPCs that carry the legacy marker tag ([Constants.Vpc.LEGACY_TAG_KEY]), which every easy-db-lab VPC has.
     *
     * @param dryRun If true, only discover and report resources without deleting
     * @param includePackerVpc If true, include the packer infrastructure VPC
     * @return TeardownResult with information about deleted resources or errors
     */
    fun teardownAllTagged(
        dryRun: Boolean = false,
        includePackerVpc: Boolean = false,
    ): TeardownResult {
        log.info { "Starting teardown of all tagged VPCs (dryRun=$dryRun, includePackerVpc=$includePackerVpc)" }
        eventBus.emit(Event.Infra.VpcTeardownSearching(Constants.Vpc.LEGACY_TAG_KEY, Constants.Vpc.TAG_VALUE))

        val vpcIds = vpcService.findVpcsByTag(Constants.Vpc.LEGACY_TAG_KEY, Constants.Vpc.TAG_VALUE)

        if (vpcIds.isEmpty()) {
            eventBus.emit(Event.Infra.VpcTeardownNoneFound(Constants.Vpc.LEGACY_TAG_KEY, Constants.Vpc.TAG_VALUE))
            return TeardownResult.success(emptyList())
        }

        eventBus.emit(Event.Infra.VpcTeardownFound(vpcIds.size))

        val allResources = mutableListOf<DiscoveredResources>()
        val errors = mutableListOf<String>()

        for (vpcId in vpcIds) {
            val resources = discoverResources(vpcId)
            when {
                // Skip packer VPC unless explicitly included
                resources.isPackerVpc() && !includePackerVpc -> eventBus.emit(Event.Infra.PackerVpcSkipping(vpcId))
                else -> allResources.add(resources)
            }
        }

        if (dryRun) {
            return TeardownResult.success(allResources)
        }

        // Execute teardown for each VPC
        for (resources in allResources) {
            val result = executeVpcTeardown(resources)
            if (!result.success) {
                errors.addAll(result.errors)
            }
        }

        return if (errors.isEmpty()) {
            TeardownResult.success(allResources)
        } else {
            TeardownResult.failure(errors, allResources)
        }
    }

    /**
     * Tears down the packer infrastructure VPC.
     *
     * @param dryRun If true, only discover and report resources without deleting
     * @return TeardownResult with information about deleted resources or errors
     */
    fun teardownPackerInfrastructure(dryRun: Boolean = false): TeardownResult {
        log.info { "Starting teardown of packer infrastructure (dryRun=$dryRun)" }
        eventBus.emit(Event.Infra.PackerVpcSearching)

        val packerVpcId = vpcService.findVpcByName(InfrastructureConfig.PACKER_VPC_NAME)

        if (packerVpcId == null) {
            eventBus.emit(Event.Infra.PackerVpcNotFound(InfrastructureConfig.PACKER_VPC_NAME))
            return TeardownResult.success(emptyList())
        }

        return teardownVpc(packerVpcId, dryRun)
    }

    // ==================== Private Teardown Implementation ====================

    /**
     * Executes the actual teardown of a VPC's resources in phases.
     *
     * Phase 1 (Parallel): EMR, OpenSearch, EC2, NAT gateways
     * Phase 2: Wait for ENIs to clear
     * Phase 3 (Sequential): Security groups, route tables, subnets, IGW, VPC
     *
     * @param resources The discovered resources to delete
     * @return TeardownResult with information about the operation
     */
    private fun executeVpcTeardown(resources: DiscoveredResources): TeardownResult {
        val errors = mutableListOf<String>()

        guarded {
            eventBus.emit(
                Event.Infra.VpcTeardownStarting(
                    vpcId = resources.vpcId,
                    vpcName = resources.vpcName,
                ),
            )

            // Phase 1: Parallel resource termination
            val phase1Result = executePhase1Parallel(resources)
            errors.addAll(phase1Result.errors)

            if (phase1Result.hasFatalFailure) {
                return TeardownResult.failure(errors, listOf(resources))
            }

            // Phase 2: Wait for lingering ENIs to clear
            waitForEniCleanup(resources, errors)

            // Phase 3: Sequential VPC networking cleanup
            revokeAllSecurityGroupRules(resources, errors)
            deleteSecurityGroups(resources, errors)
            deleteRouteTables(resources, errors)
            deleteSubnets(resources, errors)
            deleteInternetGateway(resources, errors)
            if (resources.ownsVpc) deleteVpc(resources, errors)
        }.onFailure { errors.add(logError("Unexpected error during teardown", it)) }

        return if (errors.isEmpty()) {
            TeardownResult.success(resources)
        } else {
            TeardownResult.failure(errors, listOf(resources))
        }
    }

    // ==================== Phase 1: Parallel Resource Termination ====================

    /**
     * Executes Phase 1 tasks in parallel using CompletableFuture.
     *
     * Each task collects errors into its own local list to avoid thread-safety issues.
     * After all tasks complete, errors are merged and fatal failures are checked.
     */
    private fun executePhase1Parallel(resources: DiscoveredResources): Phase1Result {
        val emrFuture =
            CompletableFuture.supplyAsync {
                terminateEmrClusters(resources)
            }
        val openSearchFuture =
            CompletableFuture.supplyAsync {
                deleteOpenSearchDomains(resources)
            }
        val ec2Future =
            CompletableFuture.supplyAsync {
                terminateEc2Instances(resources)
            }
        val natFuture =
            CompletableFuture.supplyAsync {
                deleteNatGateways(resources)
            }

        // Wait for all tasks to complete
        CompletableFuture.allOf(emrFuture, openSearchFuture, ec2Future, natFuture).join()

        val emrResult = emrFuture.get()
        val openSearchResult = openSearchFuture.get()
        val ec2Result = ec2Future.get()
        val natResult = natFuture.get()

        val allErrors = mutableListOf<String>()
        allErrors.addAll(emrResult.errors)
        allErrors.addAll(openSearchResult.errors)
        allErrors.addAll(ec2Result.errors)
        allErrors.addAll(natResult.errors)

        // Fatal if any critical task failed (EMR, OpenSearch, or EC2)
        val hasFatalFailure = !emrResult.success || !openSearchResult.success || !ec2Result.success

        return Phase1Result(errors = allErrors, hasFatalFailure = hasFatalFailure)
    }

    private fun terminateEmrClusters(resources: DiscoveredResources): TeardownStepResult {
        if (resources.emrClusterIds.isEmpty()) return TeardownStepResult.success()
        return guarded {
            emrService.terminateClusters(resources.emrClusterIds)
            emrService.waitForClustersTerminated(resources.emrClusterIds)
            TeardownStepResult.success()
        }.getOrElse { TeardownStepResult.failure(logError("Failed to terminate EMR clusters", it)) }
    }

    private fun deleteOpenSearchDomains(resources: DiscoveredResources): TeardownStepResult {
        if (resources.openSearchDomainNames.isEmpty()) return TeardownStepResult.success()

        eventBus.emit(Event.Infra.OpenSearchDomainsDeleting(resources.openSearchDomainNames.size))

        val errors = mutableListOf<String>()
        val domainsToWait = mutableListOf<String>()

        resources.openSearchDomainNames.forEach { domainName ->
            guarded {
                openSearchService.deleteDomain(domainName)
                domainsToWait.add(domainName)
            }.onFailure { errors.add(logError("Failed to delete OpenSearch domain $domainName", it)) }
        }

        // Wait for all domains to be fully deleted before proceeding
        // OpenSearch domains have ENIs in the VPC that block security group/subnet deletion
        var allDeleted = true
        domainsToWait.forEach { domainName ->
            guarded { openSearchService.waitForDomainDeleted(domainName) }.onFailure {
                errors.add(logError("Timeout waiting for OpenSearch domain $domainName to delete", it))
                eventBus.emit(Event.Infra.OpenSearchDomainStillDeleting(domainName))
                allDeleted = false
            }
        }

        return TeardownStepResult(success = allDeleted, errors = errors)
    }

    private fun terminateEc2Instances(resources: DiscoveredResources): TeardownStepResult {
        if (resources.instanceIds.isEmpty()) return TeardownStepResult.success()
        return guarded {
            vpcService.terminateInstances(resources.instanceIds)
            vpcService.waitForInstancesTerminated(resources.instanceIds)
            TeardownStepResult.success()
        }.getOrElse { TeardownStepResult.failure(logError("Failed to terminate instances", it)) }
    }

    private fun deleteNatGateways(resources: DiscoveredResources): TeardownStepResult {
        if (resources.natGatewayIds.isEmpty()) return TeardownStepResult.success()
        return guarded {
            resources.natGatewayIds.forEach { vpcService.deleteNatGateway(it) }
            vpcService.waitForNatGatewaysDeleted(resources.natGatewayIds)
            TeardownStepResult.success()
        }.getOrElse {
            // NAT gateway failure is non-fatal
            TeardownStepResult(success = true, errors = listOf(logError("Failed to delete NAT gateways", it)))
        }
    }

    // ==================== Phase 2: ENI Wait ====================

    private fun waitForEniCleanup(
        resources: DiscoveredResources,
        errors: MutableList<String>,
    ) {
        guarded {
            if (resources.ownsVpc) {
                vpcService.waitForNetworkInterfacesCleared(resources.vpcId)
            } else {
                // Other clusters' interfaces share the VPC; only this cluster's subnets must drain.
                vpcService.waitForNetworkInterfacesClearedInSubnets(resources.subnetIds)
            }
        }.onFailure {
            // ENI timeout is non-fatal — teardown continues, errors recorded
            errors.add(logError("Timeout waiting for network interfaces to clear in VPC ${resources.vpcId}", it))
            eventBus.emit(Event.Infra.NetworkInterfacesStillActive)
        }
    }

    // ==================== Phase 3: Sequential VPC Cleanup ====================

    private fun revokeAllSecurityGroupRules(
        resources: DiscoveredResources,
        errors: MutableList<String>,
    ) {
        if (resources.securityGroupIds.isEmpty()) return

        eventBus.emit(Event.Infra.SecurityGroupRulesRevoking(resources.securityGroupIds.size))

        resources.securityGroupIds.forEach { sgId ->
            guarded {
                vpcService.revokeSecurityGroupRules(sgId)
            }.onFailure { errors.add(logError("Failed to revoke rules from security group $sgId", it)) }
        }
    }

    private fun deleteSecurityGroups(
        resources: DiscoveredResources,
        errors: MutableList<String>,
    ) {
        resources.securityGroupIds.forEach { sgId ->
            guarded { vpcService.deleteSecurityGroup(sgId) }.onFailure { errors.add(logError("Failed to delete security group $sgId", it)) }
        }
    }

    private fun deleteRouteTables(
        resources: DiscoveredResources,
        errors: MutableList<String>,
    ) {
        resources.routeTableIds.forEach { rtId ->
            guarded { vpcService.deleteRouteTable(rtId) }.onFailure { errors.add(logError("Failed to delete route table $rtId", it)) }
        }
    }

    private fun deleteSubnets(
        resources: DiscoveredResources,
        errors: MutableList<String>,
    ) {
        resources.subnetIds.forEach { subnetId ->
            guarded { vpcService.deleteSubnet(subnetId) }.onFailure { errors.add(logError("Failed to delete subnet $subnetId", it)) }
        }
    }

    private fun deleteInternetGateway(
        resources: DiscoveredResources,
        errors: MutableList<String>,
    ) {
        resources.internetGatewayId?.let { igwId ->
            guarded {
                // A kept VPC keeps its main route table, which still routes to this gateway.
                if (!resources.ownsVpc) vpcService.deleteRoutesToInternetGateway(resources.vpcId, igwId)
                vpcService.detachInternetGateway(igwId, resources.vpcId)
                vpcService.deleteInternetGateway(igwId)
            }.onFailure { errors.add(logError("Failed to delete internet gateway $igwId", it)) }
        }
    }

    private fun deleteVpc(
        resources: DiscoveredResources,
        errors: MutableList<String>,
    ) {
        guarded {
            vpcService.deleteVpc(resources.vpcId)
            eventBus.emit(Event.Infra.VpcDeleted(resources.vpcId))
        }.onFailure { errors.add(logError("Failed to delete VPC ${resources.vpcId}", it)) }
    }

    /**
     * Runs one teardown step and turns the failures a step can really throw into a failed [Result]:
     * an AWS SDK error ([SdkException]), a poll that ran out of time ([AwsTimeoutException]) and a
     * waiter that gave up through `error()` ([IllegalStateException]).  Anything else is a defect
     * and propagates.
     */
    private inline fun <T> guarded(step: () -> T): Result<T> =
        try {
            Result.success(step())
        } catch (e: SdkException) {
            Result.failure(e)
        } catch (e: AwsTimeoutException) {
            Result.failure(e)
        } catch (e: IllegalStateException) {
            Result.failure(e)
        }

    private fun logError(
        message: String,
        e: Throwable,
    ): String {
        val error = "$message: ${e.message}"
        log.error(e) { error }
        return error
    }
}

/**
 * Result of a single teardown step, used for thread-safe error collection
 * in parallel Phase 1 tasks.
 */
data class TeardownStepResult(
    val success: Boolean,
    val errors: List<String> = emptyList(),
) {
    companion object {
        fun success(): TeardownStepResult = TeardownStepResult(success = true)

        fun failure(error: String): TeardownStepResult = TeardownStepResult(success = false, errors = listOf(error))
    }
}

/**
 * Aggregated result of all Phase 1 parallel tasks.
 */
data class Phase1Result(
    val errors: List<String>,
    val hasFatalFailure: Boolean,
)
