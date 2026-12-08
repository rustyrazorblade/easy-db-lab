package com.rustyrazorblade.easydblab.configuration.aws

import com.rustyrazorblade.easydblab.common.AwsConstants
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.TargetInitConfig

/**
 * The init settings only an AWS cluster has: the AMI, the EBS volume of the database nodes, and the
 * optional EMR (Spark) cluster and OpenSearch domain.
 *
 * Only the AWS adapter packages read these, through [InitConfig.aws]; `init` builds them. In
 * `state.json` they sit flat under `initConfig`, beside the neutral fields ([FlatInitConfig]).
 */
data class AwsInitConfig(
    val ami: String = "",
    val ebsType: String = "NONE",
    val ebsSize: Int = 256,
    val ebsIops: Int = 3000,
    val ebsThroughput: Int = 125,
    val ebsOptimized: Boolean = false,
    val sparkEnabled: Boolean = false,
    val sparkMasterInstanceType: String = Constants.InstanceTypes.SPARK,
    val sparkWorkerInstanceType: String = Constants.InstanceTypes.SPARK,
    val sparkWorkerCount: Int = 3,
    val sparkReleaseLabel: String = AwsConstants.EMR.DEFAULT_RELEASE_LABEL,
    val opensearchEnabled: Boolean = false,
    val opensearchInstanceType: String = AwsConstants.OpenSearch.DEFAULT_INSTANCE_TYPE,
    val opensearchInstanceCount: Int = AwsConstants.OpenSearch.DEFAULT_INSTANCE_COUNT,
    val opensearchVersion: String = AwsConstants.OpenSearch.DEFAULT_VERSION,
    val opensearchEbsSize: Int = AwsConstants.OpenSearch.DEFAULT_EBS_SIZE_GB,
) : TargetInitConfig {
    override val kind: String
        get() = TYPE

    companion object {
        /** The kind of an AWS init config. */
        const val TYPE = "aws"
    }
}

/** This cluster's AWS init settings; fails naming the target's kind when the cluster is not on AWS. */
val InitConfig.aws: AwsInitConfig
    get() =
        when (val target = target) {
            is AwsInitConfig -> target
            else -> error("This command needs an AWS cluster, but the cluster's init settings are for '${target.kind}'.")
        }

/** This init config with [change] applied to its AWS settings. */
fun InitConfig.withAws(change: (AwsInitConfig) -> AwsInitConfig): InitConfig = copy(target = change(aws))
