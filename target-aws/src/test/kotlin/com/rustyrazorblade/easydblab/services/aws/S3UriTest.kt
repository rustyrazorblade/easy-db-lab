package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ClusterStoragePath
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

/** The S3 adapter's rendering of a neutral path: `s3://` URIs and the EMR log layout. */
class S3UriTest {
    private val clusterPath =
        ClusterStoragePath.from(ClusterState(name = "myproject", s3Bucket = "acct-bucket", clusterId = "def456"))

    @Test
    fun `renders a cluster path with its bucket and full prefix`() {
        assertThat(S3Uri.of(clusterPath.spark().resolve("app.jar")))
            .isEqualTo("s3://acct-bucket/clusters/myproject-def456/spark/app.jar")
    }

    @Test
    fun `renders a bucket root with no trailing slash`() {
        assertThat(S3Uri.of(ClusterStoragePath.root("my-bucket"))).isEqualTo("s3://my-bucket")
    }

    @Test
    fun `parses a URI with a key`() {
        val path = S3Uri.parse("s3://my-bucket/path/to/file.jar")

        assertThat(path.bucket).isEqualTo("my-bucket")
        assertThat(path.getKey()).isEqualTo("path/to/file.jar")
    }

    @Test
    fun `parses a bucket-only URI`() {
        val path = S3Uri.parse("s3://my-bucket")

        assertThat(path.bucket).isEqualTo("my-bucket")
        assertThat(path.getKey()).isEmpty()
    }

    @Test
    fun `parse and render round trip`() {
        val original = "s3://test-bucket/spark/jars/app-1.0.jar"

        assertThat(S3Uri.of(S3Uri.parse(original))).isEqualTo(original)
    }

    @Test
    fun `parse refuses a URI of another scheme or none`() {
        assertThatThrownBy { S3Uri.parse("https://example.com/file.jar") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("s3://")
        assertThatThrownBy { S3Uri.parse("my-bucket/file.jar") }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `parse refuses a URI with no bucket`() {
        assertThatThrownBy { S3Uri.parse("s3://") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("bucket")
    }

    @Test
    fun `parse refuses an empty bucket instead of reading the key as the bucket`() {
        assertThatThrownBy { S3Uri.parse("s3:///key") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("bucket")
    }

    @Test
    fun `the S3 store renders and parses only its own scheme`() {
        val store = S3ObjectStore(mock())

        assertThat(store.uriOf(clusterPath.config())).isEqualTo("s3://acct-bucket/clusters/myproject-def456/config")
        assertThat(store.parseUri("s3://b/k/app.jar")).isEqualTo(ClusterStoragePath.fromKey("b", "k/app.jar"))
        assertThat(store.parseUri("/tmp/app.jar")).isNull()
        assertThat(store.parseUri("https://example.com/app.jar")).isNull()
    }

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
