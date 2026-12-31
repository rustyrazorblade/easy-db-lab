package com.rustyrazorblade.easydblab.configuration.eks

import com.rustyrazorblade.easydblab.configuration.Location
import com.rustyrazorblade.easydblab.configuration.TargetContractTest
import com.rustyrazorblade.easydblab.configuration.profile.Destination
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsCredentials
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.eks.Eks
import com.rustyrazorblade.easydblab.services.aws.eks.AwsEksTargetPlugin
import com.rustyrazorblade.easydblab.services.aws.eks.EksServices
import com.rustyrazorblade.easydblab.services.lifecycle.ClusterProvisioning
import com.rustyrazorblade.easydblab.services.lifecycle.ClusterTeardown
import com.rustyrazorblade.easydblab.services.lifecycle.StatusSections
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.koin.core.annotation.KoinInternalApi

/**
 * The target contract for [AwsEksTargetPlugin]: its ten EKS events, its setup module that binds the
 * EKS flow, and its lifecycle module, which binds the three ports and the internal wiring they share
 * and nothing a root binding could collide with.
 */
class AwsEksTargetContractTest : TargetContractTest() {
    override val sampleDestination: Destination =
        AwsEksDestination(AwsEksLocation("us-west-2"), AwsCredentials.AwsProfile("contract"), accountBucket = "contract-bucket")

    override val changedLocation: Location = AwsEksLocation("eu-west-1")

    override val providerEventSamples: List<Event.Provider> =
        listOf(
            Eks.ClusterCreating("edl-eks-demo-1a2b3c4d", listOf("192.0.2.10/32")),
            Eks.ClusterActive("edl-eks-demo-1a2b3c4d", "https://ABCDEF.gr7.us-west-2.eks.amazonaws.com"),
            Eks.NodeGroupCreating("edl-eks-demo-1a2b3c4d-db", 3),
            Eks.NodeGroupActive("edl-eks-demo-1a2b3c4d-db"),
            Eks.EndpointUpdating("edl-eks-demo-1a2b3c4d", listOf("203.0.113.7/32")),
            Eks.ClusterDeleting("edl-eks-demo-1a2b3c4d"),
            Eks.ClusterDeleted("edl-eks-demo-1a2b3c4d"),
            Eks.NodeGroupDeleting("edl-eks-demo-1a2b3c4d-db"),
            Eks.NodeGroupDeleted("edl-eks-demo-1a2b3c4d-db"),
            Eks.WaitProgress("cluster edl-eks-demo-1a2b3c4d", "CREATING", 30),
        )

    override val expectedProviderEventCount: Int = 10

    override val bindsSetupFlow: Boolean = true

    @OptIn(KoinInternalApi::class)
    @Test
    fun `the lifecycle module binds the three ports and the internal wiring, nothing else`() {
        val bound =
            AwsEksTargetPlugin()
                .module(null)
                .mappings.values
                .map { it.beanDefinition.primaryType }

        assertThat(bound).containsExactlyInAnyOrder(
            ClusterProvisioning::class,
            ClusterTeardown::class,
            StatusSections::class,
            EksServices::class,
        )
    }
}
