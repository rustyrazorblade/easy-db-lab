package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ClusterDatastore
import com.rustyrazorblade.easydblab.configuration.ClusterDatastores
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.ReservedDatastore
import com.rustyrazorblade.easydblab.configuration.ServerType
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.io.File

/**
 * [KitRefVars] resolves each kit-ref arg on its own, under its own prefix: installed kits through the
 * real [DefaultKitEndpointResolver] over fixture kits in the workspace, reserved datastores through a
 * lambda [ClusterDatastores] fake.
 */
class KitRefVarsTest : BaseKoinTest() {
    private val dbHost = ClusterHost("1.2.3.4", "10.0.1.5", "db0", "us-west-2a", "i-db0")
    private val appHost = ClusterHost("1.2.3.5", "10.0.3.7", "app0", "us-west-2a", "i-app0")

    private val state =
        ClusterState(
            name = "test-cluster",
            hosts = mapOf(ServerType.Database to listOf(dbHost), ServerType.Stress to listOf(appHost)),
        )

    /** No pod serves any one-pod endpoint, so such an endpoint reads as unserved. */
    private val resolver = DefaultKitEndpointResolver(KitEndpointHost { _, _ -> Result.success(emptyList()) })

    private val portNeverCalled = ClusterDatastores { _, datastore -> error("the port was asked for $datastore") }

    private fun kitRefVars(datastores: ClusterDatastores = portNeverCalled) = KitRefVars(resolver, datastores, context)

    private fun kitRefArg(
        flag: String,
        variable: String,
        prefix: String = Constants.Kit.DEFAULT_KIT_REF_PREFIX,
    ) = KitArgSpec(flag = flag, variable = variable, type = KitArgSpec.ArgType.KIT_REF, prefix = prefix)

    private val temporal =
        KitConfig(
            name = "temporal",
            args = listOf(kitRefArg("--target", "TARGET"), kitRefArg("--visibility", "VISIBILITY", prefix = "VISIBILITY")),
        )

    private fun writeKit(
        name: String,
        yaml: String,
    ) {
        val dir = File(context.workingDirectory, name).also { it.mkdirs() }
        File(dir, Constants.Kit.CONFIG_FILE).writeText(yaml)
    }

    private fun writePgKit(
        name: String,
        nodeType: String,
    ) = writeKit(
        name,
        """
        name: $name
        endpoints:
          - name: PG
            node-type: $nodeType
            port: 5432
            type: postgresql
            database: app
        """.trimIndent(),
    )

    @Test
    fun reservedCqlInjectsPrefixedCqlVars() {
        val datastores = ClusterDatastores { _, _ -> ClusterDatastore.Cql(listOf("10.0.1.6", "10.0.1.5"), 9042, "us-west-2") }

        val vars = kitRefVars(datastores).resolve(temporal, mapOf("TARGET" to "cassandra"), state, UnservedEndpoints.FAIL)

        assertThat(vars).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                "TARGET_CQL_HOSTS" to "10.0.1.5,10.0.1.6",
                "TARGET_CQL_PORT" to "9042",
                "TARGET_CQL_DATACENTER" to "us-west-2",
            ),
        )
    }

    @Test
    fun reservedOpenSearchInjectsUrlSigningRegion() {
        val asked = mutableListOf<ReservedDatastore>()
        val datastores =
            ClusterDatastores { _, datastore ->
                asked += datastore
                ClusterDatastore.OpenSearch("https://search.example:443", "aws-sigv4", "us-west-2")
            }

        val vars = kitRefVars(datastores).resolve(temporal, mapOf("VISIBILITY" to "opensearch"), state, UnservedEndpoints.FAIL)

        assertThat(asked).containsExactly(ReservedDatastore.OPENSEARCH)
        assertThat(vars).containsExactlyInAnyOrderEntriesOf(
            mapOf(
                "VISIBILITY_OPENSEARCH_URL" to "https://search.example:443",
                "VISIBILITY_OPENSEARCH_SIGNING" to "aws-sigv4",
                "VISIBILITY_OPENSEARCH_REGION" to "us-west-2",
            ),
        )
    }

    @Test
    fun twoArgsEachInjectOnlyTheirOwnPrefix() {
        writePgKit("pga", nodeType = "db")
        writePgKit("pgb", nodeType = "app")

        val vars =
            kitRefVars().resolve(temporal, mapOf("TARGET" to "pga", "VISIBILITY" to "pgb"), state, UnservedEndpoints.FAIL)

        assertThat(vars).containsEntry("TARGET_PG_HOST", "10.0.1.5")
        assertThat(vars).containsEntry("VISIBILITY_PG_HOST", "10.0.3.7")
        assertThat(vars.keys).allSatisfy { assertThat(it).matches("(TARGET|VISIBILITY)_PG_.*") }
    }

    @Test
    fun blankOptionalArgInjectsNothingAndCallsNothing() {
        val vars = kitRefVars().resolve(temporal, mapOf("TARGET" to "", "VISIBILITY" to " "), state, UnservedEndpoints.FAIL)

        assertThat(vars).isEmpty()
    }

    @Test
    fun reservedUnavailableThrowsNotServedWithRemedy() {
        val datastores = ClusterDatastores { _, _ -> ClusterDatastore.Unavailable("Cassandra is not running", "Run 'cassandra start'") }

        assertThatThrownBy { kitRefVars(datastores).resolve(temporal, mapOf("TARGET" to "cassandra"), state, UnservedEndpoints.FAIL) }
            .isInstanceOfSatisfying(TargetEndpointNotServedException::class.java) { e ->
                assertThat(e.targetKit).isEqualTo("cassandra")
                assertThat(e.endpointName).isEqualTo("cql")
                assertThat(e.reason).isEqualTo("Cassandra is not running")
                assertThat(e.remedy).isEqualTo("Run 'cassandra start'")
            }
    }

    @Test
    fun installedTargetNotServedCarriesStartRemedy() {
        writeKit(
            "trino",
            """
            name: trino
            endpoints:
              - name: UI
                node-type: db
                port: 8080
                type: http
                pod-selector: app=trino
            """.trimIndent(),
        )

        assertThatThrownBy { kitRefVars().resolve(temporal, mapOf("TARGET" to "trino"), state, UnservedEndpoints.FAIL) }
            .isInstanceOfSatisfying(TargetEndpointNotServedException::class.java) { e ->
                assertThat(e.remedy).isEqualTo("Start it with 'trino start' and check it with 'trino status'")
            }
    }

    @Test
    fun teardownOmitsReservedVarsWithoutCallingPort() {
        val vars =
            kitRefVars().resolve(temporal, mapOf("TARGET" to "cassandra", "VISIBILITY" to "opensearch"), state, UnservedEndpoints.OMIT)

        assertThat(vars).isEmpty()
    }

    /**
     * In teardown, a recorded kit-ref target whose kit.yaml does not decode gives no vars and does
     * not stop the phase: the other arg's target still resolves.
     */
    @Test
    fun teardownWithAnUnreadableTargetStillResolvesTheOtherArg() {
        writeKit("broken", "this: is: not: valid: yaml: {{{{")
        writePgKit("pgb", nodeType = "app")

        val vars =
            kitRefVars().resolve(temporal, mapOf("TARGET" to "broken", "VISIBILITY" to "pgb"), state, UnservedEndpoints.OMIT)

        assertThat(vars).containsEntry("VISIBILITY_PG_HOST", "10.0.3.7")
        assertThat(vars.keys).noneMatch { it.startsWith("TARGET_") }
    }
}
