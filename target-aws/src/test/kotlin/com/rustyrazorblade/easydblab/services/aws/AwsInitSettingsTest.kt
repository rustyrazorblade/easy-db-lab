package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.common.AwsConstants
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.configuration.aws.aws
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

/**
 * Tests for the functions through which neutral code reads the AWS init settings.
 */
class AwsInitSettingsTest {
    private val awsSettings =
        AwsInitConfig(
            ami = "ami-0123456789abcdef0",
            ebsType = "gp3",
            sparkMasterInstanceType = "m7i.4xlarge",
            sparkWorkerInstanceType = "r7i.4xlarge",
            sparkWorkerCount = 7,
            sparkReleaseLabel = "emr-7.1.0",
            opensearchEnabled = true,
            opensearchInstanceType = "r7g.large.search",
            opensearchInstanceCount = 4,
            opensearchVersion = "2.13",
            opensearchEbsSize = 300,
        )

    private fun initConfig(name: String = "lab") = InitConfig(name = name, target = awsSettings)

    @ParameterizedTest
    @CsvSource(
        "lab, lab-os",
        "abcdefghijklmnopqrstuvwxy, abcdefghijklmnopqrstuvwxy-os",
        "abcdefghijklmnopqrstuvwxyz, abcdefghijklmnopqrstuvwxyz-o",
    )
    fun `the OpenSearch domain is the cluster name with -os, cut to the domain name limit`(
        name: String,
        expected: String,
    ) {
        val config = initConfig(name).openSearchDomainConfig("subnet-1", "sg-1", "acct", "us-west-2", emptyMap())

        assertThat(config.domainName).isEqualTo(expected).hasSizeLessThanOrEqualTo(AwsConstants.OpenSearch.DOMAIN_NAME_MAX_LENGTH)
    }

    @Test
    fun `the OpenSearch domain takes the shape init chose`() {
        val config = initConfig().openSearchDomainConfig("subnet-1", "sg-1", "acct", "us-west-2", mapOf("k" to "v"))

        assertThat(config.instanceType).isEqualTo("r7g.large.search")
        assertThat(config.instanceCount).isEqualTo(4)
        assertThat(config.ebsVolumeSize).isEqualTo(300)
        assertThat(config.engineVersion).isEqualTo("OpenSearch_2.13")
        assertThat(config.securityGroupIds).containsExactly("sg-1")
    }

    @Test
    fun `recording an EMR cluster built from the init settings enables Spark and changes nothing else`() {
        val config = initConfig()
        val emr = config.emrClusterConfig("subnet-1", "sg-1", "key", ClusterState(name = "lab"), emptyMap())

        val recorded = config.withEmr(emr)

        assertThat(recorded.aws).isEqualTo(awsSettings.copy(sparkEnabled = true))
        assertThat(recorded.copy(target = awsSettings)).isEqualTo(config)
    }

    @Test
    fun `recording an EMR cluster of another shape replaces only the Spark shape and release`() {
        val emr =
            EmrClusterProvisioningConfig(
                clusterName = "lab",
                masterInstanceType = "m5.xlarge",
                workerInstanceType = "m5.2xlarge",
                workerCount = 4,
                releaseLabel = "emr-7.5.0",
                subnetId = "subnet-1",
                securityGroupId = "sg-1",
                keyName = "key",
                clusterState = ClusterState(name = "lab"),
                tags = emptyMap(),
            )

        val recorded = initConfig().withEmr(emr).aws

        assertThat(recorded).isEqualTo(
            awsSettings.copy(
                sparkEnabled = true,
                sparkMasterInstanceType = "m5.xlarge",
                sparkWorkerInstanceType = "m5.2xlarge",
                sparkWorkerCount = 4,
                sparkReleaseLabel = "emr-7.5.0",
            ),
        )
    }
}
