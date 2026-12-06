package com.rustyrazorblade.easydblab.services.aws

import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.KitStoreVariables
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

/**
 * [S3KitStore] renders the kit storage contract as S3. The table covers a cluster with and without a
 * data bucket, in two regions and for two kits: the data goes to the data bucket when there is one
 * and to the account bucket otherwise, and the backups always go to the account bucket under
 * `<kit>-backups/`, so a backup outlives the cluster that made it. The account bucket is in a
 * region of its own, and every URL into it, and the endpoint and region a client signs for when
 * the data lives in it, carry that region, not the cluster's.
 */
class S3KitStoreTest {
    /** One row: the cluster's buckets and region, the kit, and the variables S3 must give it. */
    data class Case(
        val dataBucket: String,
        val region: String,
        val kit: String,
        val expected: KitStoreVariables,
    ) {
        override fun toString() = "kit=$kit data bucket='$dataBucket' region=$region"
    }

    private val lookups = mutableListOf<String>()
    private val store =
        S3KitStore { bucket ->
            lookups += bucket
            check(bucket == ACCOUNT) { "only the account bucket's region is looked up, not $bucket's" }
            ACCOUNT_REGION
        }

    @ParameterizedTest
    @MethodSource("cases")
    fun `the variables name the kit's S3 locations, in each bucket's own region, and the node's identity`(case: Case) {
        val state =
            ClusterState(
                name = "lab",
                s3Bucket = ACCOUNT,
                dataBucket = case.dataBucket,
                initConfig = InitConfig(region = case.region),
            )

        assertThat(store.variables(state, case.kit)).isEqualTo(case.expected)
    }

    @ParameterizedTest
    @MethodSource("partialStates")
    fun `a URL or endpoint is empty or well formed, whatever the cluster has recorded`(state: ClusterState) {
        val variables = store.variables(state, "mydb")

        listOf(variables.url, variables.backupUrl).forEach { url ->
            assertThat(url).satisfiesAnyOf({ assertThat(it).isEmpty() }, { assertThat(it).matches(WELL_FORMED_URL) })
        }
        assertThat(variables.endpoint).satisfiesAnyOf(
            { assertThat(it).isEmpty() },
            { assertThat(it).matches(WELL_FORMED_ENDPOINT) },
        )
        assertThat(variables.endpoint.isEmpty()).isEqualTo(variables.region.isEmpty())
    }

    @Test
    fun `the account bucket's region is looked up once, however many kits ask`() {
        val state = ClusterState(name = "lab", s3Bucket = ACCOUNT, dataBucket = DATA, initConfig = InitConfig(region = "us-west-2"))

        listOf("clickhouse", "mydb", "clickhouse").forEach { store.variables(state, it) }

        assertThat(lookups).containsExactly(ACCOUNT)
    }

    companion object {
        private val WELL_FORMED_URL = Regex("""https://[a-z0-9-]+\.s3\.[a-z0-9-]+\.amazonaws\.com/[a-z0-9-]+/""").toPattern()
        private val WELL_FORMED_ENDPOINT = Regex("""https://s3\.[a-z0-9-]+\.amazonaws\.com""").toPattern()

        private const val ACCOUNT = "acct-bucket"
        private const val ACCOUNT_REGION = "ap-south-1"
        private const val DATA = "data-bucket"

        /** Every mix of a recorded or missing account bucket, data bucket and region. */
        @JvmStatic
        fun partialStates(): List<ClusterState> =
            listOf(null, ACCOUNT).flatMap { account ->
                listOf("", DATA).flatMap { data ->
                    listOf(null, "", "us-west-2").map { region ->
                        ClusterState(
                            name = "lab",
                            s3Bucket = account,
                            dataBucket = data,
                            initConfig = region?.let { InitConfig(region = it) },
                        )
                    }
                }
            }

        /** With no data bucket the data lives in the account bucket, so it signs for that bucket's region. */
        private fun expected(
            dataBucket: String,
            clusterRegion: String,
            kit: String,
        ): KitStoreVariables {
            val dataRegion = if (dataBucket == ACCOUNT) ACCOUNT_REGION else clusterRegion
            return KitStoreVariables(
                scheme = "s3",
                bucket = dataBucket,
                prefix = "$kit/",
                url = "https://$dataBucket.s3.$dataRegion.amazonaws.com/$kit/",
                backupBucket = ACCOUNT,
                backupPrefix = "$kit-backups/",
                backupUrl = "https://$ACCOUNT.s3.$ACCOUNT_REGION.amazonaws.com/$kit-backups/",
                endpoint = "https://s3.$dataRegion.amazonaws.com",
                region = dataRegion,
                credentials = KitStoreVariables.NODE_IDENTITY,
            )
        }

        @JvmStatic
        fun cases(): List<Case> =
            listOf("us-west-2", "eu-central-1").flatMap { region ->
                listOf("clickhouse", "mydb").flatMap { kit ->
                    listOf(
                        Case(DATA, region, kit, expected(DATA, region, kit)),
                        Case("", region, kit, expected(ACCOUNT, region, kit)),
                    )
                }
            }
    }
}
