package com.rustyrazorblade.easydblab.configuration

/**
 * The managed Spark cluster a Spark job runs on, as the provider reports it (an EMR cluster on AWS).
 *
 * @property clusterId The provider's cluster ID (an EMR ID such as "j-ABC123XYZ")
 * @property name The cluster name
 * @property masterPublicDns The public DNS name of the master node
 * @property state The current state of the cluster
 */
data class SparkClusterInfo(
    val clusterId: String,
    val name: String,
    val masterPublicDns: String?,
    val state: String,
)
