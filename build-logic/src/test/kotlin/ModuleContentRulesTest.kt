import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

/**
 * The jar-entry rules behind `checkModuleContent`, one table per rule: each row is an entry name and
 * whether the rule flags it. The names that must pass matter as much as the ones that must fail: a
 * rule that flags `Breaks3Way` or `events/Event$Ec2` would make the neutral module impossible to build.
 */
class ModuleContentRulesTest {
    data class Row(
        val entry: String,
        val flagged: Boolean,
    ) {
        override fun toString() = "$entry -> ${if (flagged) "flagged" else "allowed"}"
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("providerRows")
    fun providerNamedFlagsProviderClassesAndPackagesOnly(row: Row) {
        assertThat(ModuleContentRules.providerNamed(listOf(row.entry)).isNotEmpty()).isEqualTo(row.flagged)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("resourceRows")
    fun manifestResourcesFlagsRootOnlyResources(row: Row) {
        assertThat(ModuleContentRules.manifestResources(listOf(row.entry)).isNotEmpty()).isEqualTo(row.flagged)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("referenceRows")
    fun builderReferencesFlagsRootBuilderPackages(row: Row) {
        assertThat(ModuleContentRules.builderReferences(listOf(row.entry)).isNotEmpty()).isEqualTo(row.flagged)
    }

    companion object {
        private const val PKG = "com/rustyrazorblade/easydblab"

        @JvmStatic
        fun providerRows(): List<Row> =
            ModuleContentRules.PROVIDER_TOKENS.flatMap { token ->
                listOf(
                    Row("$PKG/${token}Thing.class", true),
                    Row("$PKG/Some${token}Store.class", true),
                    Row("$PKG/${token.lowercase()}/Thing.class", true),
                )
            } +
                listOf(
                    Row("$PKG/AWSResource.class", true),
                    Row("$PKG/configuration/EMRClusterState.class", true),
                    Row("$PKG/events/Event.class", false),
                    // Nested binary names are checked, each part on its own.
                    Row("$PKG/common/Constants\$AWS.class", true),
                    Row("$PKG/common/Constants\$AwsThing.class", true),
                    Row("$PKG/events/Event\$Infra\$S3Uploaded.class", true),
                    Row("$PKG/common/Constants\$ObjectStorage.class", false),
                    Row("$PKG/events/Event\$Infra\$\$serializer.class", false),
                    Row("$PKG/Thing\$awsLambda\$1.class", false),
                    // The AWS event domains and their nested classes, until #1304 moves them out.
                    Row("$PKG/events/Event\$Ec2.class", false),
                    Row("$PKG/events/Event\$Ec2\$InstancesLaunched.class", false),
                    Row("$PKG/events/Event\$AwsSetup\$\$serializer.class", false),
                    Row("$PKG/events/Event\$Ssh\$SsmToolsMissing\$Reason.class", false),
                    Row("$PKG/events/Event\$Ssh\$SsmToolsMissingToo.class", true),
                    Row("$PKG/events/Event\$Setup\$AwsSomethingNew.class", true),
                    Row("$PKG/events/Event\$Ec2Extra.class", true),
                    Row("$PKG/events/Other\$Ec2.class", true),
                    Row("$PKG/Breaks3Way.class", false),
                    Row("$PKG/Awsome.class", false),
                    Row("$PKG/configuration/ClusterState.class", false),
                    Row("$PKG/awsx/Thing.class", false),
                    Row("META-INF/MANIFEST.MF", false),
                )

        @JvmStatic
        fun resourceRows(): List<Row> =
            listOf(
                Row("kits/x/kit.yaml", true),
                Row("$PKG/kits/x/kit.yaml", true),
                Row("$PKG/commands/k8s/core/deploy.yaml", true),
                Row("dashboards/overview.json", true),
                Row("$PKG/configuration/loki/loki.yaml", true),
                Row("$PKG/configuration/otel/collector.yaml", true),
                Row("$PKG/configuration/sidecar/cassandra-sidecar.yaml", true),
                Row("$PKG/configuration/emr/otel-collector-config.yaml", false),
                Row("$PKG/configuration/cassandra/otel-stress-sidecar-config.yaml", true),
                Row("$PKG/configuration/clickhouse/config.xml", true),
                Row("$PKG/configuration/ClusterState.class", false),
                Row("$PKG/configuration/loki/", false),
                Row("$PKG/help/up.txt", false),
                Row("META-INF/kits/x.txt", false),
                Row("loki/notes.txt", false),
            )

        @JvmStatic
        fun referenceRows(): List<Row> =
            ModuleContentRules.MANIFEST_BUILDER_PACKAGES.map { Row("${it}SomeManifestBuilder", true) } +
                ModuleContentRules.MANIFEST_BUILDER_CLASSES.map { Row(it, true) } +
                listOf(
                    Row("$PKG/configuration/PodPlacement", false),
                    Row("$PKG/configuration/ClusterState", false),
                    Row("$PKG/configuration/profile/Profile", false),
                    Row("$PKG/configuration/lokiish/Thing", false),
                )
    }
}
