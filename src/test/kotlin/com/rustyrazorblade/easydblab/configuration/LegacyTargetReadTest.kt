package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.configuration.aws.awsStateSerializers
import com.rustyrazorblade.easydblab.configuration.aws.network
import com.rustyrazorblade.easydblab.configuration.aws.vpcId
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsLocation
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * The read of a `state.json` written before the target was recorded: where the region comes from,
 * that it fails rather than guess one, and that it leaves the file alone until the next save.
 */
class LegacyTargetReadTest {
    @TempDir
    lateinit var workspace: File

    private val stateFile by lazy { File(workspace, "state.json") }
    private val manager by lazy { ClusterStateManager(stateFile, ClusterStateFormat(awsStateSerializers, LegacyTargetRead { ACTIVE })) }

    @Test
    fun `the region is initConfig's even when the infrastructure records another`() {
        stateFile.writeText(
            """
            {
              "name": "legacy",
              "initConfig": { "region": "eu-west-1", "ami": "ami-1" },
              "infrastructure": { "vpcId": "vpc-1", "region": "ap-south-1" },
              "vpcId": "vpc-1"
            }
            """.trimIndent(),
        )

        val state = manager.load()

        assertThat(state.target?.profile).isEqualTo(ACTIVE)
        assertThat(state.target?.location).isEqualTo(AwsLocation("eu-west-1"))
        assertThat(state.region()).isEqualTo("eu-west-1")
        assertThat(state.vpcId).isEqualTo("vpc-1")
        assertThat(state.network).isEqualTo(InfrastructureState(vpcId = "vpc-1"))
    }

    @Test
    fun `the region is the infrastructure's when the file has no initConfig`() {
        stateFile.writeText("""{ "name": "legacy", "infrastructure": { "vpcId": "vpc-1", "region": "ap-south-1" } }""")

        assertThat(manager.load().region()).isEqualTo("ap-south-1")
    }

    @Test
    fun `an initConfig with no region fails naming the file, never reading the infrastructure's or the profile's`() {
        stateFile.writeText(
            """{ "name": "legacy", "initConfig": { "ami": "ami-1" }, "infrastructure": { "vpcId": "vpc-1", "region": "ap-south-1" } }""",
        )

        assertThatThrownBy { manager.load() }
            .isInstanceOf(SerializationException::class.java)
            .hasMessageContaining(stateFile.absolutePath)
            .hasMessageContaining("no target and no region")
    }

    @Test
    fun `a blank initConfig region fails, never falling back to the infrastructure's`() {
        stateFile.writeText(
            """{ "name": "legacy", "initConfig": { "region": " " }, "infrastructure": { "vpcId": "vpc-1", "region": "ap-south-1" } }""",
        )

        assertThatThrownBy { manager.load() }
            .isInstanceOf(SerializationException::class.java)
            .hasMessageContaining("no target and no region")
    }

    @Test
    fun `an infrastructure that holds only the region records no infrastructure`() {
        stateFile.writeText("""{ "name": "legacy", "infrastructure": { "region": "ap-south-1" } }""")

        val target = manager.load().target

        assertThat(target?.location).isEqualTo(AwsLocation("ap-south-1"))
        assertThat(target?.infrastructure).isNull()
    }

    @Test
    fun `a file holding only vpcSupplied false records no infrastructure`() {
        stateFile.writeText("""{ "name": "legacy", "initConfig": { "region": "eu-west-1" }, "vpcSupplied": false }""")

        assertThat(manager.load().target?.infrastructure).isNull()
    }

    @Test
    fun `a malformed vpcSupplied fails the load naming the file`() {
        stateFile.writeText("""{ "name": "legacy", "initConfig": { "region": "eu-west-1" }, "vpcSupplied": "yes" }""")

        assertThatThrownBy { manager.load() }
            .isInstanceOf(SerializationException::class.java)
            .hasMessageContaining(stateFile.absolutePath)
    }

    @Test
    fun `the AWS init fields share no name with the neutral init fields, so none moves under target by mistake`() {
        assertThat(AwsInitConfig.serializer().descriptor.names())
            .doesNotContainAnyElementsOf(InitConfig.serializer().descriptor.names())
    }

    @Test
    fun `a file with no initConfig and no infrastructure fails naming the file`() {
        stateFile.writeText("""{ "name": "legacy" }""")

        assertThatThrownBy { manager.load() }
            .isInstanceOf(SerializationException::class.java)
            .hasMessageContaining(stateFile.absolutePath)
            .hasMessageContaining("no initConfig.region")
            // The workspace check adds the only remedy, so the read must not offer an in-place repair.
            .hasMessageNotContaining("Add the cluster's region")
    }

    @Test
    fun `loading never writes the file, and the next save records the active profile`() {
        val legacy = """{ "name": "legacy", "initConfig": { "region": "eu-west-1" } }"""
        stateFile.writeText(legacy)

        manager.load()
        assertThat(stateFile.readText()).isEqualTo(legacy)

        manager.update { }
        val target =
            Json
                .parseToJsonElement(stateFile.readText())
                .jsonObject
                .getValue("target")
                .jsonObject
        assertThat(target.getValue("profile").jsonPrimitive.content).isEqualTo(ACTIVE)
        assertThat(
            target
                .getValue("location")
                .jsonObject
                .getValue("region")
                .jsonPrimitive.content,
        ).isEqualTo("eu-west-1")
        assertThat(
            Json
                .parseToJsonElement(stateFile.readText())
                .jsonObject
                .getValue("initConfig")
                .jsonObject,
        ).doesNotContainKey("region")
    }

    @Test
    fun `a file that records a target is read as it is, whatever the active profile`() {
        stateFile.writeText("""{ "name": "legacy", "initConfig": { "region": "eu-west-1" } }""")
        manager.update { }

        val other = ClusterStateManager(stateFile, ClusterStateFormat(awsStateSerializers, LegacyTargetRead { "other" }))

        assertThat(other.load().target?.profile).isEqualTo(ACTIVE)
    }

    private fun SerialDescriptor.names(): Set<String> = (0 until elementsCount).map(::getElementName).toSet()

    private companion object {
        const val ACTIVE = "lab"
    }
}
