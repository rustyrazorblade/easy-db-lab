package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class ClusterConfigDataTest {
    private val control = ClusterHost("1.2.3.4", "10.0.0.5", "control0", "us-west-2a")

    private val state =
        ClusterState(
            name = "lab",
            clusterId = "abc123",
            s3Bucket = "acct-bucket",
            initConfig = InitConfig(target = AwsInitConfig(), tenant = "acme"),
            target = TestProfiles.awsTarget("us-east-1"),
        )

    @Test
    fun `publishes the tenant so every producer reads it from one place`() {
        val data = ClusterConfigData.of(control, state)

        assertThat(data).containsEntry("tenant", "acme")
    }

    @Test
    fun `a cluster without a tenant publishes the default tenant`() {
        val data = ClusterConfigData.of(control, state.copy(initConfig = null))

        assertThat(data).containsEntry("tenant", "default")
    }

    @Test
    fun `publishes the region of the cluster's recorded location`() {
        assertThat(ClusterConfigData.of(control, state)).containsEntry("aws_region", "us-east-1")
    }

    @Test
    fun `a state with no target fails naming init`() {
        assertThatThrownBy { ClusterConfigData.of(control, state.copy(target = null)) }
            .hasMessageContaining("Run 'init'")
    }

    @Test
    fun `publishes the metrics and logs backend prefixes`() {
        val data = ClusterConfigData.of(control, state)

        assertThat(data)
            .containsEntry("metrics_s3_prefix", "mimir")
            .containsEntry("logs_s3_prefix", "loki")
            .containsEntry("traces_s3_prefix", "tempo")
            .containsEntry("cluster_name", "lab-abc123")
    }
}
