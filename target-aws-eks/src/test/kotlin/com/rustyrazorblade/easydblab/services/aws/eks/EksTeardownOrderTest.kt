package com.rustyrazorblade.easydblab.services.aws.eks

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * The order `down` removes an EKS cluster in, on the real SDK adapters: the cluster is deleted only
 * after a describe sees the node group gone, and the network interfaces EKS left are deleted
 * before the subnets they sit in.
 */
class EksTeardownOrderTest {
    @TempDir
    lateinit var dir: File

    private lateinit var world: SdkEksWorld

    @BeforeEach
    fun upFirst() {
        world = SdkEksWorld(dir)
        world.upAlreadyRan()
        world.eks.deletingLooks = DELETING_LOOKS
    }

    private companion object {
        const val DELETING_LOOKS = 3
    }

    @Test
    fun `the cluster is deleted after the describe that sees the node group gone`() {
        world.run(EksCommand.DOWN)

        val log = world.log
        val between = log.subList(log.indexOf("DeleteNodegroup"), log.indexOf("DeleteCluster") + 1)
        assertThat(between).isEqualTo(
            listOf("DeleteNodegroup") + List(DELETING_LOOKS + 1) { "DescribeNodegroup" } + listOf("DescribeCluster", "DeleteCluster"),
        )
        assertThat(world.eks.nodegroup.state).isNull()
        assertThat(world.eks.cluster.state).isNull()
    }

    @Test
    fun `the network interfaces EKS left are deleted before the subnets`() {
        world.run(EksCommand.DOWN)

        val log = world.log
        assertThat(log.count { it == "DeleteNetworkInterface" }).isEqualTo(2)
        assertThat(log.lastIndexOf("DeleteNetworkInterface")).isLessThan(log.indexOf("DeleteSubnet"))
        assertThat(log.indexOf("DeleteVpc")).isGreaterThan(log.lastIndexOf("DescribeCluster"))
        assertThat(world.ec2.resources).isEmpty()
    }
}
