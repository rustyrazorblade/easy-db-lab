package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The EMR log layout under a cluster's prefix, as `s3://` URIs and keys. */
class EmrLogPathsTest {
    private val clusterPath =
        ClusterStoragePath.from(ClusterState(name = "myproject", s3Bucket = "acct-bucket", clusterId = "def456"))

    @Test
    fun `the EMR logs sit under the cluster prefix in spark emr-logs`() {
        assertThat(S3Uri.of(EmrLogPaths.root(clusterPath)))
            .isEqualTo("s3://acct-bucket/clusters/myproject-def456/spark/emr-logs")
    }

    @Test
    fun `a step log is under its cluster and step`() {
        assertThat(EmrLogPaths.stepLog(clusterPath, "j-1", "s-2", "stderr.gz").getKey())
            .isEqualTo("clusters/myproject-def456/spark/emr-logs/j-1/steps/s-2/stderr.gz")
    }
}
