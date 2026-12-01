package com.rustyrazorblade.easydblab.configuration.stress

import com.rustyrazorblade.easydblab.common.Constants

/**
 * Configuration for starting a stress job: the input of [StressJobManifestBuilder].
 *
 * @property jobName Unique name for the job
 * @property image Container image for cassandra-easy-stress
 * @property args Arguments to pass to cassandra-easy-stress
 * @property contactPoints Cassandra contact points
 * @property tags User-provided tags for OTel resource attributes
 * @property promPort Prometheus metrics port for the stress process
 */
data class StressJobConfig(
    val jobName: String,
    val image: String,
    val args: List<String>,
    val contactPoints: String,
    val tags: Map<String, String> = emptyMap(),
    val promPort: Int = Constants.Stress.PROMETHEUS_PORT,
)
