package com.rustyrazorblade.easydblab.configuration.aws

import com.rustyrazorblade.easydblab.configuration.Location
import com.rustyrazorblade.easydblab.configuration.TargetContractTest
import com.rustyrazorblade.easydblab.configuration.profile.Destination
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsCredentials
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsDestination
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsLocation
import com.rustyrazorblade.easydblab.events.Event

/**
 * The target contract for [AwsTargetPlugin]. The AWS events are still neutral `Event` domains, so the
 * module holds no [Event.Provider] class until 5c moves them, and its setup module binds no flow.
 */
class AwsTargetContractTest : TargetContractTest() {
    override val sampleDestination: Destination =
        AwsDestination(
            location = AwsLocation("us-west-2"),
            credentials = AwsCredentials.AwsProfile("contract"),
            keyName = "contract-key",
            accountBucket = "contract-bucket",
        )

    override val changedLocation: Location = AwsLocation("eu-west-1")

    override val providerEventSamples: List<Event.Provider> = emptyList()

    override val expectedProviderEventCount: Int = 0

    // Root binds the AWS setup flow until 5c moves it into the AWS setup module.
    override val bindsSetupFlow: Boolean = false
}
