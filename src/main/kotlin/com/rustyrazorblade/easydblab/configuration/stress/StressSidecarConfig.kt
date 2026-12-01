package com.rustyrazorblade.easydblab.configuration.stress

import com.rustyrazorblade.easydblab.configuration.TemplateService

/**
 * The OTel collector config that every stress job's sidecar container reads, and the names of the
 * ConfigMap that carries it into the stress namespace.
 *
 * It exists apart from the Job so the Job's pod spec ([StressJobManifestBuilder]) and the job
 * lifecycle can change without touching the ConfigMap, and the reverse. The Job only needs the
 * ConfigMap's [CONFIG_MAP_NAME] and the config file's [FILE_NAME]; this class owns the content and
 * the names, and `DefaultStressJobService` creates the ConfigMap in the cluster.
 */
class StressSidecarConfig(
    private val templateService: TemplateService,
) {
    /** The sidecar config from its classpath resource. */
    fun render(): String =
        templateService
            .fromResource(
                this::class.java,
                "/com/rustyrazorblade/easydblab/configuration/cassandra/$FILE_NAME",
            ).substitute()

    companion object {
        /** Name of the ConfigMap the Job mounts at `/etc/otel`. */
        const val CONFIG_MAP_NAME = "otel-stress-sidecar-config"

        /** Key of the collector config in the ConfigMap, and its resource file name. */
        const val FILE_NAME = "otel-stress-sidecar-config.yaml"
    }
}
