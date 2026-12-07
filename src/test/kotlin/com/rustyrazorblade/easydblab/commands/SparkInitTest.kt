package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.commands.spark.SparkInit
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InfrastructureState
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.SparkClusterState
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.configuration.aws.aws
import com.rustyrazorblade.easydblab.services.aws.EMRProvisioningService
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.test.get
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class SparkInitTest : BaseKoinTest() {
    private lateinit var mockEmrProvisioningService: EMRProvisioningService
    private val testClusterStateManager: ClusterStateManager get() = get()

    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single {
                    mock<EMRProvisioningService>().also {
                        mockEmrProvisioningService = it
                    }
                }
            },
        )

    private fun saveState(state: ClusterState) {
        testClusterStateManager.replace(state)
    }

    @Test
    fun `should fail when infrastructure is not provisioned`() {
        saveState(
            ClusterState(
                name = "test",
                initConfig = InitConfig(target = AwsInitConfig(), name = "test"),
                infrastructure = null,
            ),
        )

        // Initialize mocks
        get<EMRProvisioningService>()

        val cmd = SparkInit()

        assertThatThrownBy { cmd.execute() }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("Infrastructure not provisioned")
    }

    @Test
    fun `should fail when initConfig is missing`() {
        saveState(
            ClusterState(
                name = "test",
                initConfig = null,
                infrastructure =
                    InfrastructureState(
                        vpcId = "vpc-123",
                        region = "us-west-2",
                        subnetIds = listOf("subnet-123"),
                        securityGroupId = "sg-456",
                    ),
            ),
        )

        get<EMRProvisioningService>()

        val cmd = SparkInit()

        assertThatThrownBy { cmd.execute() }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("Init configuration not found")
    }

    @Test
    fun `should fail when EMR cluster already exists`() {
        saveState(
            ClusterState(
                name = "test",
                initConfig = InitConfig(target = AwsInitConfig(), name = "test"),
                infrastructure =
                    InfrastructureState(
                        vpcId = "vpc-123",
                        region = "us-west-2",
                        subnetIds = listOf("subnet-123"),
                        securityGroupId = "sg-456",
                    ),
                emrCluster =
                    SparkClusterState(
                        clusterId = "j-EXISTING",
                        clusterName = "test-spark",
                        state = "WAITING",
                    ),
                s3Bucket = "easy-db-lab-test",
            ),
        )

        get<EMRProvisioningService>()

        val cmd = SparkInit()

        assertThatThrownBy { cmd.execute() }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("EMR cluster already exists")
    }

    @Test
    fun `should provision EMR and update state correctly`() {
        saveState(
            ClusterState(
                name = "test",
                initConfig = InitConfig(target = AwsInitConfig(), name = "test"),
                infrastructure =
                    InfrastructureState(
                        vpcId = "vpc-123",
                        region = "us-west-2",
                        subnetIds = listOf("subnet-123"),
                        securityGroupId = "sg-456",
                    ),
                s3Bucket = "easy-db-lab-test",
            ),
        )

        val expectedEmr =
            SparkClusterState(
                clusterId = "j-NEW123",
                clusterName = "test-spark",
                masterPublicDns = "master.dns.amazonaws.com",
                state = "WAITING",
            )

        get<EMRProvisioningService>()

        whenever(
            mockEmrProvisioningService.provisionEmrCluster(any()),
        ).thenReturn(expectedEmr)

        val cmd = SparkInit()
        cmd.masterInstanceType = "m5.2xlarge"
        cmd.workerInstanceType = "m5.4xlarge"
        cmd.workerCount = 5
        cmd.execute()

        // Verify state was saved with EMR cluster info
        val savedState = testClusterStateManager.load()
        assertThat(savedState.emrCluster).isNotNull
        assertThat(savedState.emrCluster?.clusterId).isEqualTo("j-NEW123")
        assertThat(savedState.emrCluster?.masterPublicDns).isEqualTo("master.dns.amazonaws.com")

        // Verify initConfig was updated with spark settings
        val aws = requireNotNull(savedState.initConfig).aws
        assertThat(aws.sparkEnabled).isTrue()
        assertThat(aws.sparkMasterInstanceType).isEqualTo("m5.2xlarge")
        assertThat(aws.sparkWorkerInstanceType).isEqualTo("m5.4xlarge")
        assertThat(aws.sparkWorkerCount).isEqualTo(5)
    }

    @Test
    fun `should call EMRProvisioningService with correct parameters`() {
        saveState(
            ClusterState(
                name = "test",
                initConfig = InitConfig(target = AwsInitConfig(), name = "myenv"),
                infrastructure =
                    InfrastructureState(
                        vpcId = "vpc-123",
                        region = "us-west-2",
                        subnetIds = listOf("subnet-abc"),
                        securityGroupId = "sg-xyz",
                    ),
                s3Bucket = "easy-db-lab-test",
                clusterId = "cluster-id-123",
            ),
        )

        val expectedEmr =
            SparkClusterState(
                clusterId = "j-RESULT",
                clusterName = "myenv-spark",
                state = "WAITING",
            )

        get<EMRProvisioningService>()

        whenever(
            mockEmrProvisioningService.provisionEmrCluster(any()),
        ).thenReturn(expectedEmr)

        val cmd = SparkInit()
        cmd.masterInstanceType = "m5.xlarge"
        cmd.workerInstanceType = "m5.2xlarge"
        cmd.workerCount = 4
        cmd.execute()

        verify(mockEmrProvisioningService).provisionEmrCluster(
            argThat { config ->
                config.clusterName == "myenv" &&
                    config.masterInstanceType == "m5.xlarge" &&
                    config.workerInstanceType == "m5.2xlarge" &&
                    config.workerCount == 4 &&
                    config.subnetId == "subnet-abc" &&
                    config.securityGroupId == "sg-xyz" &&
                    config.keyName == "test-key"
            },
        )
    }
}
