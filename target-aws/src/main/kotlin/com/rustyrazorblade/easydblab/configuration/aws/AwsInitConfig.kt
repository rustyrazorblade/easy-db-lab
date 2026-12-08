package com.rustyrazorblade.easydblab.configuration.aws

import com.rustyrazorblade.easydblab.common.AwsConstants
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.TargetInitConfig
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The init settings only an AWS cluster has: the AMI, the EBS volume of the database nodes, and the
 * optional EMR (Spark) cluster and OpenSearch domain.
 *
 * Only the AWS adapter packages read these, through [InitConfig.aws]; `init` builds them with a
 * [Builder], so it never names this class. In `state.json` they sit under `initConfig.target`, with
 * `type` `aws`.
 */
@Serializable
@SerialName(AwsInitConfig.TYPE)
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

    /**
     * Builds the AWS settings of one `init`. Every field starts at the [AwsInitConfig] default, and
     * [build] returns the neutral type, so `init` sets the fields it took from the command line and
     * never names the AWS class.
     */
    class Builder {
        private var config = AwsInitConfig()

        /** Sets the AMI, blank to pick the newest one at `up`. */
        fun ami(ami: String) = apply { config = config.copy(ami = ami) }

        /** Sets the database nodes' EBS volume. */
        fun ebs(
            type: String,
            size: Int,
            iops: Int,
            throughput: Int,
            optimized: Boolean,
        ) = apply {
            config = config.copy(ebsType = type, ebsSize = size, ebsIops = iops, ebsThroughput = throughput, ebsOptimized = optimized)
        }

        /** Sets the EMR cluster `up` creates when [enabled]. */
        fun spark(
            enabled: Boolean,
            masterInstanceType: String,
            workerInstanceType: String,
            workerCount: Int,
            releaseLabel: String,
        ) = apply {
            config =
                config.copy(
                    sparkEnabled = enabled,
                    sparkMasterInstanceType = masterInstanceType,
                    sparkWorkerInstanceType = workerInstanceType,
                    sparkWorkerCount = workerCount,
                    sparkReleaseLabel = releaseLabel,
                )
        }

        /** Sets the OpenSearch domain `up` creates when [enabled]. */
        fun opensearch(
            enabled: Boolean,
            instanceType: String,
            instanceCount: Int,
            version: String,
            ebsSize: Int,
        ) = apply {
            config =
                config.copy(
                    opensearchEnabled = enabled,
                    opensearchInstanceType = instanceType,
                    opensearchInstanceCount = instanceCount,
                    opensearchVersion = version,
                    opensearchEbsSize = ebsSize,
                )
        }

        /** The settings as built. */
        fun build(): TargetInitConfig = config
    }

    companion object {
        /** The kind of an AWS init config, and its `type` in `state.json`. */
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
