package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.providers.aws.DiscoveredInstance
import com.rustyrazorblade.easydblab.providers.aws.InstanceCreationConfig
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import software.amazon.awssdk.services.ec2.Ec2Client
import software.amazon.awssdk.services.ec2.model.DescribeInstanceTypesRequest
import software.amazon.awssdk.services.ec2.model.DescribeInstanceTypesResponse
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest
import software.amazon.awssdk.services.ec2.model.DescribeInstancesResponse
import software.amazon.awssdk.services.ec2.model.HttpTokensState
import software.amazon.awssdk.services.ec2.model.Instance
import software.amazon.awssdk.services.ec2.model.InstanceState
import software.amazon.awssdk.services.ec2.model.InstanceStateName
import software.amazon.awssdk.services.ec2.model.InstanceTypeInfo
import software.amazon.awssdk.services.ec2.model.Placement
import software.amazon.awssdk.services.ec2.model.ProcessorInfo
import software.amazon.awssdk.services.ec2.model.Reservation
import software.amazon.awssdk.services.ec2.model.ResourceType
import software.amazon.awssdk.services.ec2.model.RunInstancesRequest
import software.amazon.awssdk.services.ec2.model.RunInstancesResponse
import software.amazon.awssdk.services.ec2.model.Tag

internal class EC2InstanceServiceTest {
    private val mockEc2Client: Ec2Client = mock()
    private val ec2InstanceService =
        EC2InstanceService(
            mockEc2Client,
            com.rustyrazorblade.easydblab.events
                .EventBus(),
            region = "us-west-2",
        )

    @Test
    fun `findInstancesByClusterId should return empty map when no instances found`() {
        val response =
            DescribeInstancesResponse
                .builder()
                .reservations(emptyList())
                .build()

        whenever(mockEc2Client.describeInstances(any<DescribeInstancesRequest>())).thenReturn(response)

        val result = ec2InstanceService.findInstancesByClusterId("test-cluster-id")

        assertThat(result).isEmpty()
    }

    @Test
    fun `findInstancesByClusterId should return instances grouped by ServerType`() {
        val cassandraInstance =
            createInstance(
                instanceId = "i-db0",
                serverType = "db",
                alias = "db0",
                az = "us-east-1a",
            )
        val stressInstance =
            createInstance(
                instanceId = "i-app0",
                serverType = "app",
                alias = "app0",
                az = "us-east-1b",
            )
        val controlInstance =
            createInstance(
                instanceId = "i-control0",
                serverType = "control",
                alias = "control0",
                az = "us-east-1c",
            )

        val response =
            DescribeInstancesResponse
                .builder()
                .reservations(
                    Reservation.builder().instances(cassandraInstance, stressInstance, controlInstance).build(),
                ).build()

        whenever(mockEc2Client.describeInstances(any<DescribeInstancesRequest>())).thenReturn(response)

        val result = ec2InstanceService.findInstancesByClusterId("test-cluster-id")

        assertThat(result).hasSize(3)
        assertThat(result[ServerType.Cassandra]).hasSize(1)
        assertThat(result[ServerType.Stress]).hasSize(1)
        assertThat(result[ServerType.Control]).hasSize(1)

        val cassandra = result[ServerType.Cassandra]!!.first()
        assertThat(cassandra.instanceId).isEqualTo("i-db0")
        assertThat(cassandra.alias).isEqualTo("db0")
        assertThat(cassandra.availabilityZone).isEqualTo("us-east-1a")
        assertThat(cassandra.serverType).isEqualTo(ServerType.Cassandra)
    }

    @Test
    fun `findInstancesByClusterId should handle multiple instances of same type`() {
        val db0 =
            createInstance(
                instanceId = "i-db0",
                serverType = "db",
                alias = "db0",
                az = "us-east-1a",
            )
        val db1 =
            createInstance(
                instanceId = "i-db1",
                serverType = "db",
                alias = "db1",
                az = "us-east-1b",
            )
        val db2 =
            createInstance(
                instanceId = "i-db2",
                serverType = "db",
                alias = "db2",
                az = "us-east-1c",
            )

        val response =
            DescribeInstancesResponse
                .builder()
                .reservations(
                    Reservation.builder().instances(db0, db1, db2).build(),
                ).build()

        whenever(mockEc2Client.describeInstances(any<DescribeInstancesRequest>())).thenReturn(response)

        val result = ec2InstanceService.findInstancesByClusterId("test-cluster-id")

        assertThat(result).hasSize(1)
        assertThat(result[ServerType.Cassandra]).hasSize(3)

        val aliases = result[ServerType.Cassandra]!!.map { it.alias }
        assertThat(aliases).containsExactlyInAnyOrder("db0", "db1", "db2")
    }

    @Test
    fun `findInstancesByClusterId should skip instances with missing ServerType tag`() {
        val validInstance =
            createInstance(
                instanceId = "i-valid",
                serverType = "db",
                alias = "db0",
                az = "us-east-1a",
            )

        // Instance without ServerType tag
        val invalidInstance =
            Instance
                .builder()
                .instanceId("i-invalid")
                .publicIpAddress("1.2.3.4")
                .privateIpAddress("10.0.0.4")
                .state(InstanceState.builder().name(InstanceStateName.RUNNING).build())
                .placement(Placement.builder().availabilityZone("us-east-1a").build())
                .tags(
                    Tag
                        .builder()
                        .key("Name")
                        .value("orphan")
                        .build(),
                ).build()

        val response =
            DescribeInstancesResponse
                .builder()
                .reservations(
                    Reservation.builder().instances(validInstance, invalidInstance).build(),
                ).build()

        whenever(mockEc2Client.describeInstances(any<DescribeInstancesRequest>())).thenReturn(response)

        val result = ec2InstanceService.findInstancesByClusterId("test-cluster-id")

        assertThat(result[ServerType.Cassandra]).hasSize(1)
        assertThat(result[ServerType.Cassandra]!!.first().instanceId).isEqualTo("i-valid")
    }

    @Test
    fun `findInstancesByClusterId should skip instances with unknown ServerType`() {
        val validInstance =
            createInstance(
                instanceId = "i-valid",
                serverType = "db",
                alias = "db0",
                az = "us-east-1a",
            )

        // Instance with unknown ServerType
        val unknownTypeInstance =
            Instance
                .builder()
                .instanceId("i-unknown")
                .publicIpAddress("1.2.3.4")
                .privateIpAddress("10.0.0.4")
                .state(InstanceState.builder().name(InstanceStateName.RUNNING).build())
                .placement(Placement.builder().availabilityZone("us-east-1a").build())
                .tags(
                    Tag
                        .builder()
                        .key("Name")
                        .value("unknown0")
                        .build(),
                    Tag
                        .builder()
                        .key("ServerType")
                        .value("unknown_type")
                        .build(),
                ).build()

        val response =
            DescribeInstancesResponse
                .builder()
                .reservations(
                    Reservation.builder().instances(validInstance, unknownTypeInstance).build(),
                ).build()

        whenever(mockEc2Client.describeInstances(any<DescribeInstancesRequest>())).thenReturn(response)

        val result = ec2InstanceService.findInstancesByClusterId("test-cluster-id")

        assertThat(result).hasSize(1)
        assertThat(result[ServerType.Cassandra]).hasSize(1)
    }

    @Test
    fun `toClusterHost should convert DiscoveredInstance correctly`() {
        val discovered =
            DiscoveredInstance(
                instanceId = "i-123",
                publicIp = "1.2.3.4",
                privateIp = "10.0.0.1",
                alias = "db0",
                availabilityZone = "us-east-1a",
                serverType = ServerType.Cassandra,
                state = "running",
            )

        val clusterHost = discovered.toClusterHost()

        assertThat(clusterHost.publicIp).isEqualTo("1.2.3.4")
        assertThat(clusterHost.privateIp).isEqualTo("10.0.0.1")
        assertThat(clusterHost.alias).isEqualTo("db0")
        assertThat(clusterHost.availabilityZone).isEqualTo("us-east-1a")
        assertThat(clusterHost.instanceId).isEqualTo("i-123")
    }

    @Test
    fun `toClusterHost should handle null IPs`() {
        val discovered =
            DiscoveredInstance(
                instanceId = "i-123",
                publicIp = null,
                privateIp = null,
                alias = "db0",
                availabilityZone = "us-east-1a",
                serverType = ServerType.Cassandra,
                state = "running",
            )

        val clusterHost = discovered.toClusterHost()

        assertThat(clusterHost.publicIp).isEqualTo("")
        assertThat(clusterHost.privateIp).isEqualTo("")
    }

    @Test
    fun `createInstances should distribute across AZs using instanceIndex not loop index`() {
        // 3 subnets representing 3 AZs
        val subnets = listOf("subnet-a", "subnet-b", "subnet-c")

        // Config with startIndex=1 (simulating adding to existing cluster with 1 instance)
        val config =
            InstanceCreationConfig(
                serverType = ServerType.Cassandra,
                ordinals = listOf(1, 2), // Adding instances db1 and db2
                instanceType = "m5.large",
                amiId = "ami-123",
                keyName = "test-key",
                securityGroupId = "sg-123",
                subnetIds = subnets,
                iamInstanceProfile = "test-profile",
                ebsConfig = null,
                tags = mapOf("easy_cass_lab" to "1"),
                clusterName = "test-cluster",
            )

        // Mock runInstances to return a valid response
        val mockInstance =
            Instance
                .builder()
                .instanceId("i-test")
                .publicIpAddress("1.2.3.4")
                .privateIpAddress("10.0.0.1")
                .placement(Placement.builder().availabilityZone("us-east-1a").build())
                .build()

        val runResponse =
            RunInstancesResponse
                .builder()
                .instances(mockInstance)
                .build()

        whenever(mockEc2Client.runInstances(any<RunInstancesRequest>())).thenReturn(runResponse)

        ec2InstanceService.createInstances(config)

        // Capture the requests to verify subnet selection
        val requestCaptor = argumentCaptor<RunInstancesRequest>()
        verify(mockEc2Client, times(2)).runInstances(requestCaptor.capture())

        val capturedRequests = requestCaptor.allValues

        // With startIndex=1:
        // - First instance (instanceIndex=1): subnet[1 % 3] = subnet-b
        // - Second instance (instanceIndex=2): subnet[2 % 3] = subnet-c
        assertThat(capturedRequests[0].subnetId()).isEqualTo("subnet-b")
        assertThat(capturedRequests[1].subnetId()).isEqualTo("subnet-c")
    }

    @Test
    fun `createInstances should wrap around AZs correctly with startIndex`() {
        // 3 subnets representing 3 AZs
        val subnets = listOf("subnet-a", "subnet-b", "subnet-c")

        // Config with startIndex=3 (simulating adding to cluster with 3 existing instances)
        val config =
            InstanceCreationConfig(
                serverType = ServerType.Cassandra,
                ordinals = listOf(3, 4), // Adding instances db3 and db4
                instanceType = "m5.large",
                amiId = "ami-123",
                keyName = "test-key",
                securityGroupId = "sg-123",
                subnetIds = subnets,
                iamInstanceProfile = "test-profile",
                ebsConfig = null,
                tags = mapOf("easy_cass_lab" to "1"),
                clusterName = "test-cluster",
            )

        val mockInstance =
            Instance
                .builder()
                .instanceId("i-test")
                .publicIpAddress("1.2.3.4")
                .privateIpAddress("10.0.0.1")
                .placement(Placement.builder().availabilityZone("us-east-1a").build())
                .build()

        val runResponse =
            RunInstancesResponse
                .builder()
                .instances(mockInstance)
                .build()

        whenever(mockEc2Client.runInstances(any<RunInstancesRequest>())).thenReturn(runResponse)

        ec2InstanceService.createInstances(config)

        val requestCaptor = argumentCaptor<RunInstancesRequest>()
        verify(mockEc2Client, times(2)).runInstances(requestCaptor.capture())

        val capturedRequests = requestCaptor.allValues

        // With startIndex=3:
        // - First instance (instanceIndex=3): subnet[3 % 3] = subnet-a (wraps around)
        // - Second instance (instanceIndex=4): subnet[4 % 3] = subnet-b
        assertThat(capturedRequests[0].subnetId()).isEqualTo("subnet-a")
        assertThat(capturedRequests[1].subnetId()).isEqualTo("subnet-b")
    }

    @Test
    fun `createInstances names each host by its ordinal and places it in the subnet of that ordinal`() {
        val config = creationConfig(ordinals = listOf(1), subnetIds = listOf("subnet-a", "subnet-b", "subnet-c"))
        stubRunInstances()

        val created = ec2InstanceService.createInstances(config)

        val requestCaptor = argumentCaptor<RunInstancesRequest>()
        verify(mockEc2Client).runInstances(requestCaptor.capture())
        assertThat(requestCaptor.firstValue.subnetId()).isEqualTo("subnet-b")
        assertThat(created.map { it.alias }).containsExactly("db1")
    }

    @Test
    fun `createInstances puts every host in the chosen zone's subnet when one is set`() {
        val config =
            creationConfig(ordinals = listOf(1, 3), subnetIds = listOf("subnet-a", "subnet-b", "subnet-c"))
                .copy(placementSubnetId = "subnet-c")
        stubRunInstances()

        ec2InstanceService.createInstances(config)

        val requestCaptor = argumentCaptor<RunInstancesRequest>()
        verify(mockEc2Client, times(2)).runInstances(requestCaptor.capture())
        assertThat(requestCaptor.allValues.map { it.subnetId() }).containsExactly("subnet-c", "subnet-c")
    }

    private fun creationConfig(
        ordinals: List<Int>,
        subnetIds: List<String>,
    ) = InstanceCreationConfig(
        serverType = ServerType.Cassandra,
        ordinals = ordinals,
        instanceType = "m5.large",
        amiId = "ami-123",
        keyName = "test-key",
        securityGroupId = "sg-123",
        subnetIds = subnetIds,
        iamInstanceProfile = "test-profile",
        ebsConfig = null,
        tags = mapOf("easy_cass_lab" to "1"),
        clusterName = "test-cluster",
    )

    private fun stubRunInstances() {
        val instance =
            Instance
                .builder()
                .instanceId("i-test")
                .placement(Placement.builder().availabilityZone("us-west-2b").build())
                .build()
        whenever(mockEc2Client.runInstances(any<RunInstancesRequest>()))
            .thenReturn(RunInstancesResponse.builder().instances(instance).build())
    }

    @ParameterizedTest
    @EnumSource(ServerType::class)
    fun `createInstances requires IMDSv2 with hop limit 2 for every node type`(serverType: ServerType) {
        // The non-hostNetwork cilium-operator can schedule on a db or app node and must reach
        // IMDS (two hops from inside a pod) to obtain credentials for ENI allocation. Previously
        // only Control nodes received hop limit 2, which deadlocked ENI IPAM.
        val config =
            InstanceCreationConfig(
                serverType = serverType,
                ordinals = listOf(0),
                instanceType = "m5.large",
                amiId = "ami-123",
                keyName = "test-key",
                securityGroupId = "sg-123",
                subnetIds = listOf("subnet-a"),
                iamInstanceProfile = "test-profile",
                ebsConfig = null,
                tags = mapOf("easy_cass_lab" to "1"),
                clusterName = "test-cluster",
            )

        val mockInstance =
            Instance
                .builder()
                .instanceId("i-test")
                .publicIpAddress("1.2.3.4")
                .privateIpAddress("10.0.0.1")
                .placement(Placement.builder().availabilityZone("us-east-1a").build())
                .build()

        whenever(mockEc2Client.runInstances(any<RunInstancesRequest>()))
            .thenReturn(RunInstancesResponse.builder().instances(mockInstance).build())

        ec2InstanceService.createInstances(config)

        val requestCaptor = argumentCaptor<RunInstancesRequest>()
        verify(mockEc2Client).runInstances(requestCaptor.capture())

        val metadataOptions = requestCaptor.firstValue.metadataOptions()
        assertThat(metadataOptions).isNotNull
        assertThat(metadataOptions.httpPutResponseHopLimit()).isEqualTo(2)
        assertThat(metadataOptions.httpTokens()).isEqualTo(HttpTokensState.REQUIRED)
    }

    /**
     * YACE finds a cluster's EBS volumes by their `ClusterId` tag, like its instances. The
     * volumes created with an instance carried no tags, so the EBS job found none.
     */
    @Test
    fun `createInstances tags the volumes it launches with the instance's tags`() {
        val config =
            InstanceCreationConfig(
                serverType = ServerType.Cassandra,
                ordinals = listOf(0),
                instanceType = "m5.large",
                amiId = "ami-123",
                keyName = "test-key",
                securityGroupId = "sg-123",
                subnetIds = listOf("subnet-a"),
                iamInstanceProfile = "test-profile",
                ebsConfig = null,
                tags = mapOf("easy_cass_lab" to "1", "ClusterId" to "c-1"),
                clusterName = "test-cluster",
            )
        val instance =
            Instance
                .builder()
                .instanceId("i-test")
                .placement(Placement.builder().availabilityZone("us-west-2a").build())
                .build()
        whenever(mockEc2Client.runInstances(any<RunInstancesRequest>()))
            .thenReturn(RunInstancesResponse.builder().instances(instance).build())

        ec2InstanceService.createInstances(config)

        val requestCaptor = argumentCaptor<RunInstancesRequest>()
        verify(mockEc2Client).runInstances(requestCaptor.capture())
        val specs =
            requestCaptor.firstValue.tagSpecifications().associate { spec ->
                spec.resourceType() to
                    spec.tags().associate { it.key() to it.value() }
            }
        assertThat(specs.keys).containsExactlyInAnyOrder(ResourceType.INSTANCE, ResourceType.VOLUME)
        assertThat(specs.getValue(ResourceType.VOLUME))
            .containsEntry("ClusterId", "c-1")
            .containsEntry("easy_cass_lab", "1")
            .isEqualTo(specs.getValue(ResourceType.INSTANCE))
    }

    @Test
    fun `waitForInstanceStatusOk should return immediately for empty list`() {
        // Should not throw and should not call the EC2 client
        ec2InstanceService.waitForInstanceStatusOk(emptyList())

        // Verify no calls were made to the EC2 client (waiter is never created for empty list)
        // Note: The waiter uses its own client internally, so we verify no status calls were made
        verify(
            mockEc2Client,
            times(0),
        ).describeInstanceStatus(
            any<software.amazon.awssdk.services.ec2.model.DescribeInstanceStatusRequest>(),
        )
    }

    @Test
    fun `describeInstanceType resolves a type not present in the SDK enum via an instance-type filter`() {
        // A type the SDK's InstanceType enum does not know about. Routing it through
        // InstanceType.fromValue would yield UNKNOWN_TO_SDK_VERSION and a "[null]" API error.
        val newType = "x99.someday.metal"
        val typeInfo =
            InstanceTypeInfo
                .builder()
                .instanceType(newType)
                .instanceStorageSupported(true)
                .processorInfo(
                    ProcessorInfo.builder().supportedArchitecturesWithStrings("arm64").build(),
                ).build()

        whenever(mockEc2Client.describeInstanceTypes(any<DescribeInstanceTypesRequest>()))
            .thenReturn(DescribeInstanceTypesResponse.builder().instanceTypes(typeInfo).build())

        val result = ec2InstanceService.describeInstanceType(newType)

        assertThat(result.hasInstanceStore).isTrue()
        assertThat(result.supportedArchitectures).containsExactly("arm64")

        // Verify the request used an instance-type filter carrying the raw string,
        // not the SDK's InstanceType enum.
        val captor = argumentCaptor<DescribeInstanceTypesRequest>()
        verify(mockEc2Client).describeInstanceTypes(captor.capture())
        val request = captor.firstValue
        assertThat(request.instanceTypes()).isEmpty()
        assertThat(request.filters()).anySatisfy { filter ->
            assertThat(filter.name()).isEqualTo("instance-type")
            assertThat(filter.values()).containsExactly(newType)
        }
    }

    @Test
    fun `describeInstanceType throws naming the type and region when the result is empty`() {
        whenever(mockEc2Client.describeInstanceTypes(any<DescribeInstanceTypesRequest>()))
            .thenReturn(DescribeInstanceTypesResponse.builder().instanceTypes(emptyList()).build())

        assertThatThrownBy { ec2InstanceService.describeInstanceType("bogus.type") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("bogus.type")
            .hasMessageContaining("us-west-2")
    }

    @Test
    fun `describeInstanceType reports no instance store for a type without local storage`() {
        val typeInfo =
            InstanceTypeInfo
                .builder()
                .instanceType("c5.2xlarge")
                .instanceStorageSupported(false)
                .processorInfo(ProcessorInfo.builder().supportedArchitecturesWithStrings("x86_64").build())
                .build()

        val response =
            DescribeInstanceTypesResponse
                .builder()
                .instanceTypes(typeInfo)
                .build()

        whenever(mockEc2Client.describeInstanceTypes(any<DescribeInstanceTypesRequest>())).thenReturn(response)

        val result = ec2InstanceService.describeInstanceType("c5.2xlarge")

        assertThat(result.hasInstanceStore).isFalse()
        assertThat(result.supportedArchitectures).containsExactly("x86_64")
    }

    @Test
    fun `describeInstanceType follows nextToken past an empty first page to find the type`() {
        // EC2 applies the instance-type filter per page, so a common type can sit behind an empty
        // first page that still carries a nextToken. Reading only the first page would misreport
        // the type as "not found" — the bug this reproduces.
        val emptyFirstPage =
            DescribeInstanceTypesResponse
                .builder()
                .instanceTypes(emptyList())
                .nextToken("page-2-token")
                .build()
        val matchingTypeInfo =
            InstanceTypeInfo
                .builder()
                .instanceType("i4i.xlarge")
                .instanceStorageSupported(true)
                .processorInfo(ProcessorInfo.builder().supportedArchitecturesWithStrings("x86_64").build())
                .build()
        val secondPage =
            DescribeInstanceTypesResponse
                .builder()
                .instanceTypes(matchingTypeInfo)
                .build()

        whenever(mockEc2Client.describeInstanceTypes(any<DescribeInstanceTypesRequest>()))
            .thenReturn(emptyFirstPage, secondPage)

        val result = ec2InstanceService.describeInstanceType("i4i.xlarge")

        assertThat(result.hasInstanceStore).isTrue()
        assertThat(result.supportedArchitectures).containsExactly("x86_64")

        // Two pages fetched; the second request carried the first page's nextToken.
        val captor = argumentCaptor<DescribeInstanceTypesRequest>()
        verify(mockEc2Client, times(2)).describeInstanceTypes(captor.capture())
        assertThat(captor.firstValue.nextToken()).isNull()
        assertThat(captor.secondValue.nextToken()).isEqualTo("page-2-token")
    }

    @Test
    fun `describeInstanceType throws only after exhausting all pages without a match`() {
        val firstEmptyPage =
            DescribeInstanceTypesResponse
                .builder()
                .instanceTypes(emptyList())
                .nextToken("page-2-token")
                .build()
        val lastEmptyPage =
            DescribeInstanceTypesResponse
                .builder()
                .instanceTypes(emptyList())
                .build()

        whenever(mockEc2Client.describeInstanceTypes(any<DescribeInstanceTypesRequest>()))
            .thenReturn(firstEmptyPage, lastEmptyPage)

        assertThatThrownBy { ec2InstanceService.describeInstanceType("nonexistent.type") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("nonexistent.type")
            .hasMessageContaining("us-west-2")

        // The error is raised only after both pages are consulted, not on the empty first page.
        verify(mockEc2Client, times(2)).describeInstanceTypes(any<DescribeInstanceTypesRequest>())
    }

    private fun createInstance(
        instanceId: String,
        serverType: String,
        alias: String,
        az: String,
        publicIp: String = "1.2.3.4",
        privateIp: String = "10.0.0.1",
    ): Instance =
        Instance
            .builder()
            .instanceId(instanceId)
            .publicIpAddress(publicIp)
            .privateIpAddress(privateIp)
            .state(InstanceState.builder().name(InstanceStateName.RUNNING).build())
            .placement(Placement.builder().availabilityZone(az).build())
            .tags(
                Tag
                    .builder()
                    .key("Name")
                    .value(alias)
                    .build(),
                Tag
                    .builder()
                    .key("ServerType")
                    .value(serverType)
                    .build(),
                Tag
                    .builder()
                    .key("ClusterId")
                    .value("test-cluster-id")
                    .build(),
            ).build()
}
