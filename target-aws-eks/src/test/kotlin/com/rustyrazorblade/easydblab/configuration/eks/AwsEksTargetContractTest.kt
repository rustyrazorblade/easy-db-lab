package com.rustyrazorblade.easydblab.configuration.eks

import com.rustyrazorblade.easydblab.configuration.Location
import com.rustyrazorblade.easydblab.configuration.TargetContractTest
import com.rustyrazorblade.easydblab.configuration.profile.Destination
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsCredentials
import com.rustyrazorblade.easydblab.events.Event

/** The target contract for [com.rustyrazorblade.easydblab.services.aws.eks.AwsEksTargetPlugin]. The module has no events of its own, and its setup module binds the EKS flow. */
class AwsEksTargetContractTest : TargetContractTest() {
    override val sampleDestination: Destination =
        AwsEksDestination(AwsEksLocation("us-west-2"), AwsCredentials.AwsProfile("contract"), accountBucket = "contract-bucket")

    override val changedLocation: Location = AwsEksLocation("eu-west-1")

    override val providerEventSamples: List<Event.Provider> = emptyList()

    override val expectedProviderEventCount: Int = 0

    override val bindsSetupFlow: Boolean = true
}
