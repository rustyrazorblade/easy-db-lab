package com.rustyrazorblade.easydblab.configuration

import com.fasterxml.jackson.databind.ObjectMapper
import com.rustyrazorblade.easydblab.configuration.aws.FlatInitConfigModule
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Pins the `state.json` shape of [SparkClusterState], which was `EMRClusterState`: the class has a
 * neutral name now, and the file still records it under `emrCluster` with the same field names. The
 * fixture is a state with a Spark cluster in it, as main wrote it before the rename.
 */
class SparkClusterStateShapeTest {
    @Test
    fun aStateWithASparkClusterLoadsAndSavesWithTheSameJson(
        @TempDir dir: File,
    ) {
        val text = requireNotNull(javaClass.getResource("spark/spark-state.json")) { "missing fixture spark/spark-state.json" }.readText()
        val original = File(dir, "original/state.json").apply { parentFile.mkdirs() }.apply { writeText(text) }
        val saved = File(dir, "saved/state.json").apply { parentFile.mkdirs() }

        val loaded = ClusterStateManager(original, FlatInitConfigModule()).load()
        ClusterStateManager(saved, FlatInitConfigModule()).replace(loaded)

        assertThat(loaded.emrCluster).isEqualTo(
            SparkClusterState(
                clusterId = "j-ABC123XYZ",
                clusterName = "example-spark",
                masterPublicDns = "ec2-203-0-113-10.eu-central-1.compute.amazonaws.com",
                state = "WAITING",
            ),
        )
        val mapper = ObjectMapper()
        assertThat(mapper.readTree(saved)).isEqualTo(mapper.readTree(original))
    }
}
