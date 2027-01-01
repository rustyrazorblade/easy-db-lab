package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.providers.aws.withAwsRetry
import software.amazon.awssdk.services.ec2.Ec2Client
import software.amazon.awssdk.services.ec2.model.DescribeInstanceTypesRequest
import software.amazon.awssdk.services.ec2.model.Filter

/**
 * Capabilities of an EC2 instance type derived from a single `DescribeInstanceTypes` query.
 *
 * Consolidates the two facts the tool needs about an instance type — whether it has local instance
 * store, and which CPU architectures it supports — so both are obtained from one API call.
 *
 * @property hasInstanceStore true if the instance type has local (NVMe) instance store volumes
 * @property supportedArchitectures EC2 `SupportedArchitectures` strings (e.g. `["x86_64"]`)
 */
data class InstanceTypeCapabilities(
    val hasInstanceStore: Boolean,
    val supportedArchitectures: List<String>,
)

/**
 * Reads an EC2 instance type's [InstanceTypeCapabilities], for every AWS target that picks a
 * node's disk layout and CPU architecture from its instance type.
 */
class InstanceTypeReader(
    private val ec2Client: Ec2Client,
    private val region: String,
) {
    companion object {
        /**
         * Page size for `DescribeInstanceTypes`. The API applies the instance-type filter per page,
         * so a larger page reduces the number of round-trips needed to reach the matching type.
         */
        const val INSTANCE_TYPES_PAGE_SIZE = 100
    }

    /**
     * Queries the capabilities of an EC2 instance type: whether it has local instance store, and
     * its supported CPU architectures.
     *
     * The type is passed as a raw `instance-type` filter, never through the SDK's `InstanceType`
     * enum, so a type newer than the SDK works (#783). EC2 applies the filter per page, so the
     * match can sit behind an empty page; every page is read until it is found.
     *
     * @param instanceType EC2 instance type (e.g., "i3.xlarge", "c5.2xlarge")
     * @return the instance type's capabilities
     * @throws IllegalStateException if the type is unknown in the region
     */
    fun describe(instanceType: String): InstanceTypeCapabilities {
        val request =
            DescribeInstanceTypesRequest
                .builder()
                .filters(
                    Filter
                        .builder()
                        .name("instance-type")
                        .values(instanceType)
                        .build(),
                ).maxResults(INSTANCE_TYPES_PAGE_SIZE)
                .build()
        val typeInfo =
            withAwsRetry("describe-instance-type-$instanceType") {
                ec2Client.describeInstanceTypesPaginator(request).instanceTypes().firstOrNull()
            } ?: error("Instance type '$instanceType' not found in region $region")
        return InstanceTypeCapabilities(
            hasInstanceStore = typeInfo.instanceStorageSupported() == true,
            supportedArchitectures = typeInfo.processorInfo()?.supportedArchitecturesAsStrings().orEmpty(),
        )
    }
}
