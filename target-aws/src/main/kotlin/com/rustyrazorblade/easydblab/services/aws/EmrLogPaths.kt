package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.common.AwsConstants
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath

/**
 * Where EMR writes a cluster's logs: `spark/emr-logs/` under the cluster's prefix in the account
 * bucket. EMR is an AWS service, so its log layout lives in the AWS adapter, not in the neutral
 * [ClusterStoragePath].
 */
object EmrLogPaths {
    /** The EMR log directory of the cluster whose prefix is [cluster]: the cluster's `logUri`. */
    fun root(cluster: ClusterStoragePath): ClusterStoragePath = cluster.resolve(AwsConstants.EMR.S3_LOG_PREFIX)

    /** The log file [fileName] (`stderr.gz`, `stdout.gz`) of step [stepId] of EMR cluster [clusterId]. */
    fun stepLog(
        cluster: ClusterStoragePath,
        clusterId: String,
        stepId: String,
        fileName: String,
    ): ClusterStoragePath =
        root(cluster)
            .resolve(clusterId)
            .resolve("steps")
            .resolve(stepId)
            .resolve(fileName)
}
