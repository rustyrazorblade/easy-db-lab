package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.common.AwsConstants
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.aws.aws
import com.rustyrazorblade.easydblab.configuration.aws.withAws

/*
 * The AWS init settings ([com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig]) as the
 * code outside the AWS adapter uses them: `up` and `spark init` ask these functions, so only the
 * adapter reads an AWS field.
 */

/** Whether `init` asked for an EMR cluster for Spark. */
val InitConfig.emrRequested: Boolean
    get() = aws.sparkEnabled

/** Whether `init` asked for an OpenSearch domain. */
val InitConfig.openSearchRequested: Boolean
    get() = aws.opensearchEnabled

/** The AMI `init` named, or blank to resolve the newest image for [architecture]. */
fun AMIResolver.resolveAmiId(
    initConfig: InitConfig,
    architecture: String,
): Result<String> = resolveAmiId(initConfig.aws.ami, architecture)

/** The EMR cluster `init` asked for, with the instance types, worker count and release label it chose. */
fun InitConfig.emrClusterConfig(
    subnetId: String,
    securityGroupId: String,
    keyName: String,
    clusterState: ClusterState,
    tags: Map<String, String>,
): EmrClusterProvisioningConfig =
    EmrClusterProvisioningConfig(
        clusterName = name,
        masterInstanceType = aws.sparkMasterInstanceType,
        workerInstanceType = aws.sparkWorkerInstanceType,
        workerCount = aws.sparkWorkerCount,
        releaseLabel = aws.sparkReleaseLabel,
        subnetId = subnetId,
        securityGroupId = securityGroupId,
        keyName = keyName,
        clusterState = clusterState,
        tags = tags,
    )

/**
 * The OpenSearch domain `init` asked for, named after the cluster (cut to
 * [AwsConstants.OpenSearch.DOMAIN_NAME_MAX_LENGTH]).
 */
fun InitConfig.openSearchDomainConfig(
    subnetId: String,
    securityGroupId: String,
    accountId: String,
    region: String,
    tags: Map<String, String>,
): OpenSearchDomainConfig =
    OpenSearchDomainConfig(
        domainName = "$name-os".take(AwsConstants.OpenSearch.DOMAIN_NAME_MAX_LENGTH),
        instanceType = aws.opensearchInstanceType,
        instanceCount = aws.opensearchInstanceCount,
        ebsVolumeSize = aws.opensearchEbsSize,
        engineVersion = "OpenSearch_${aws.opensearchVersion}",
        subnetId = subnetId,
        securityGroupIds = listOf(securityGroupId),
        accountId = accountId,
        region = region,
        tags = tags,
    )

/** This init config recording that Spark runs on an EMR cluster of [config]'s shape. */
fun InitConfig.withEmr(config: EmrClusterProvisioningConfig): InitConfig =
    withAws {
        it.copy(
            sparkEnabled = true,
            sparkMasterInstanceType = config.masterInstanceType,
            sparkWorkerInstanceType = config.workerInstanceType,
            sparkWorkerCount = config.workerCount,
            sparkReleaseLabel = config.releaseLabel,
        )
    }
