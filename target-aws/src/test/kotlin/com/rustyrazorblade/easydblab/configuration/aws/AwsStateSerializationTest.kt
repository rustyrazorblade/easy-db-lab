package com.rustyrazorblade.easydblab.configuration.aws

import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStateFormat
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InfrastructureState
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.OpenSearchClusterState
import com.rustyrazorblade.easydblab.configuration.SparkClusterState
import com.rustyrazorblade.easydblab.configuration.Target
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsLocation
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * The AWS registrations in [awsStateSerializers] write the location, the infrastructure and the init
 * settings of an AWS cluster under `type` `aws`, read every field back, and read a block that names
 * only its type with every default, as a file from a build with fewer AWS settings does.
 */
class AwsStateSerializationTest {
    @TempDir
    lateinit var workspace: File

    private val stateFile by lazy { File(workspace, CLUSTER_STATE) }
    private val manager by lazy { ClusterStateManager(stateFile, ClusterStateFormat(awsStateSerializers) { it }) }

    private val initSettings =
        AwsInitConfig
            .Builder()
            .ami("ami-1")
            .ebs(type = "gp3", size = 512, iops = 6000, throughput = 250, optimized = true)
            .spark(
                enabled = true,
                masterInstanceType = "m5.xlarge",
                workerInstanceType = "m5.2xlarge",
                workerCount = 5,
                releaseLabel = "emr-7",
            ).opensearch(enabled = true, instanceType = "r6g.large", instanceCount = 2, version = "2.11", ebsSize = 200)
            .build()

    private val infrastructure =
        AwsInfrastructure(
            vpcId = "vpc-1",
            vpcSupplied = true,
            network = InfrastructureState("vpc-1", listOf("subnet-a"), "sg-1", "igw-1", "rtb-1"),
            emrCluster = SparkClusterState("j-1", "spark", "master.example", "WAITING"),
            openSearchDomain = OpenSearchClusterState("os", "id", "os.example", "dash.example", "Active"),
        )

    private fun JsonObject.obj(key: String): JsonObject = getValue(key).jsonObject

    @Test
    fun `every AWS field is written under type aws and read back`() {
        val state =
            ClusterState(
                name = "lab",
                initConfig = InitConfig(target = initSettings),
                target = Target("lab-profile", AwsLocation("eu-west-1"), infrastructure),
            )

        manager.replace(state)

        val loaded = manager.load()
        assertThat(loaded.initConfig?.target).isEqualTo(initSettings)
        assertThat(loaded.target).isEqualTo(state.target)
        val tree = Json.parseToJsonElement(stateFile.readText()).jsonObject
        val target = tree.obj("target")
        assertThat(
            listOf(target.obj("location"), target.obj("infrastructure"), tree.obj("initConfig").obj("target"))
                .map { it.getValue("type").jsonPrimitive.content },
        ).containsOnly("aws")
    }

    @Test
    fun `an AWS block that names only its type reads with every default`() {
        stateFile.writeText(
            """
            {
              "name": "lab",
              "target": {
                "profile": "${TestProfiles.DEFAULT_PROFILE_NAME}",
                "location": {"type": "aws", "region": "us-west-2"},
                "infrastructure": {"type": "aws"}
              },
              "initConfig": {"target": {"type": "aws"}}
            }
            """.trimIndent(),
        )

        val loaded = manager.load()

        assertThat(loaded.initConfig?.target).isEqualTo(AwsInitConfig())
        assertThat(loaded.target?.infrastructure).isEqualTo(AwsInfrastructure())
    }
}
