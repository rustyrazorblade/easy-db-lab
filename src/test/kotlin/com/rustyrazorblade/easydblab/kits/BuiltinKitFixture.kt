package com.rustyrazorblade.easydblab.kits

import com.rustyrazorblade.easydblab.TestProfiles
import com.rustyrazorblade.easydblab.configuration.ClusterHost
import com.rustyrazorblade.easydblab.configuration.ClusterState
import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.KitStore
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.configuration.aws.AwsInitConfig
import com.rustyrazorblade.easydblab.configuration.kitTemplateVariables
import com.rustyrazorblade.easydblab.services.KitConfig
import com.rustyrazorblade.easydblab.services.KitMetrics
import com.rustyrazorblade.easydblab.services.aws.S3KitStore
import com.rustyrazorblade.easydblab.services.installConfigYaml
import io.fabric8.kubernetes.api.model.HasMetadata
import io.fabric8.kubernetes.client.utils.Serialization
import java.io.File

/**
 * Loads a built-in kit from the classpath exactly as `kit install` does: `kit.yaml` through the
 * production decoder, and each manifest template through [TemplateService.renderKitTemplate] with
 * the kit's own arg defaults. Tests use it to check the contracts that span a kit's files — a
 * scrape `pod-selector` that must match the pod labels, a NodePort that must match the declared
 * endpoint — which no single file can check on its own.
 */
class BuiltinKitFixture(
    private val kitName: String,
    private val templateService: TemplateService,
    private val kitStore: KitStore = S3KitStore(),
) {
    /**
     * A cluster with one control node, two db nodes and both buckets, enough to resolve every
     * template variable.
     */
    private val clusterState =
        ClusterState(
            name = "test-cluster",
            s3Bucket = ACCOUNT_BUCKET,
            accountBucketRegion = REGION,
            dataBucket = DATA_BUCKET,
            initConfig = InitConfig(target = AwsInitConfig(), name = "test-cluster"),
            target = TestProfiles.awsTarget(REGION),
            hosts =
                mapOf(
                    ServerType.Control to listOf(host("control0", "10.0.0.5")),
                    ServerType.Database to listOf(host("db0", "10.0.1.10"), host("db1", "10.0.2.10")),
                ),
        )

    /** The workspace the rendered templates name; the fixture writes nothing there. */
    val workspace = File("/workspace")

    /** The kit's parsed `kit.yaml`. */
    val config: KitConfig by lazy {
        installConfigYaml.decodeFromString(KitConfig.serializer(), resource(KIT_YAML))
    }

    /** The kit's scrape metrics entries. */
    val scrapeMetrics: List<KitMetrics.Scrape> get() = config.metrics.filterIsInstance<KitMetrics.Scrape>()

    /** The kit's arg defaults keyed by variable, as `kit install` resolves them with no flags. */
    private val argDefaults: Map<String, String>
        get() = config.args.associate { it.variable to it.default }

    /**
     * Renders [templateFile] with the kit's arg defaults overlaid by [args], failing on any
     * placeholder left unresolved, and parses every YAML document into a fabric8 object.
     */
    fun render(
        templateFile: String,
        args: Map<String, String> = emptyMap(),
    ): List<HasMetadata> = parseManifests(renderText(templateFile, args))

    /**
     * Renders [templateFile] to text as `kit install` writes it into the kit directory, failing on
     * any placeholder left unresolved.
     */
    fun renderText(
        templateFile: String,
        args: Map<String, String> = emptyMap(),
    ): String {
        val unresolved = mutableListOf<String>()
        val rendered =
            templateService.renderKitTemplate(
                templateContent = resource(templateFile),
                vars =
                    kitTemplateVariables(
                        state = clusterState,
                        workspace = workspace,
                        kitName = kitName,
                        storageSize = "10Gi",
                        kitStore = kitStore,
                    ),
                extraVars = argDefaults + args,
            ) { unresolved.addAll(it) }
        check(unresolved.isEmpty()) { "Unresolved variables in $templateFile: $unresolved" }
        return rendered
    }

    /** Reads a file from the kit's resource directory. */
    fun resource(file: String): String =
        BuiltinKitFixture::class.java.classLoader
            .getResourceAsStream("$RESOURCE_BASE/$kitName/$file")
            ?.bufferedReader()
            ?.readText()
            ?: error("$file not found in built-in kit $kitName")

    private fun host(
        alias: String,
        privateIp: String,
    ) = ClusterHost(publicIp = "", privateIp = privateIp, alias = alias, availabilityZone = "us-west-2a")

    companion object {
        /** The account bucket of the fixture's cluster. */
        const val ACCOUNT_BUCKET = "edl-account-test"

        /** The data bucket of the fixture's cluster. */
        const val DATA_BUCKET = "edl-data-test"

        /** The region of the fixture's cluster. */
        const val REGION = "us-west-2"

        private const val RESOURCE_BASE = "com/rustyrazorblade/easydblab/kits"
        private const val KIT_YAML = "kit.yaml"
    }
}

private val DOCUMENT_SEPARATOR = Regex("(?m)^---\\s*$")

/** Parses every non-blank YAML document in [yaml] into a fabric8 object. */
fun parseManifests(yaml: String): List<HasMetadata> =
    yaml
        .split(DOCUMENT_SEPARATOR)
        .filter { doc -> doc.lines().any { it.isNotBlank() && !it.trimStart().startsWith("#") } }
        .map { Serialization.unmarshal(it, HasMetadata::class.java) }

/**
 * Parses a comma-separated `key=value` label selector, the form kits use for a scrape
 * `pod-selector` and a runtime `selector`.
 */
fun parseLabelSelector(selector: String): Map<String, String> =
    selector
        .split(",")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .associate { pair -> pair.substringBefore("=").trim() to pair.substringAfter("=").trim() }
