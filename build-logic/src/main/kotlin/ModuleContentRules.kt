/**
 * The rules on what a module other than root may ship, read from the entry names of its jar and
 * from the constant pool of each class in it.
 *
 * Two rules, each a pure function over names so a table test covers it:
 * - [providerNamed]: the neutral `:target-api` module holds no provider-named class or package, so a
 *   second cloud never has to untangle AWS from it. It reads package names, top-level class names
 *   and each nested binary name (`Constants$AWS`), with one exception: the AWS event domains
 *   and the AWS events nested in neutral domains ([AWS_EVENTS]) until #1304 moves them out.
 * - [manifestSourced]: kit, observability and database manifests and configs have one source,
 *   root's builders and packaged resources (M4). A module jar that holds a `k8s/`, `kits/`,
 *   `dashboards/` or packaged config resource, or a class that names one of root's manifest
 *   builder packages or top-level builder classes, would be a second source that drifts from root's.
 */
object ModuleContentRules {
    /** The provider names `:target-api` may not hold in a class name or a package segment. */
    val PROVIDER_TOKENS = listOf("Aws", "Ec2", "Emr", "S3", "Ssm", "Gcp", "Azure", "Eks")

    // The same names as acronyms in a class name: `AWSResource`, `EMRClusterState`.
    private val ACRONYM_TOKENS = listOf("AWS", "EC2", "EMR", "SSM", "GCP", "EKS")

    /**
     * The AWS events, the only provider-named classes `:target-api` still holds, each with every
     * class nested in it: the AWS event domains, and the AWS events nested in neutral domains. They
     * leave the module in #1304, which deletes this list. Each is an exact binary name, so a new
     * provider-named event, or a class whose name only starts with one of these, still fails.
     */
    val AWS_EVENTS =
        listOf(
            "Ec2",
            "Emr",
            "S3",
            "AwsSetup",
            "Ami",
            "OpenSearch",
            "Provision\$EmrReady",
            "Provision\$S3BucketRequired",
            "Setup\$AwsConfigured",
            "Setup\$AwsPermissionPolicyDisplay",
            "Setup\$AwsPermissionPolicyFooter",
            "Setup\$S3BucketCreated",
            "Setup\$S3BucketCreating",
            "Setup\$S3BucketUnused",
            "Ssh\$SsmToolsMissing",
        ).map { "com/rustyrazorblade/easydblab/events/Event\$$it" }

    /** Root's packages under `configuration/` that build K8s manifests (M4). */
    val MANIFEST_BUILDER_PACKAGES =
        listOf(
            "beyla",
            "compactor",
            "ebpfexporter",
            "grafana",
            "kubestatemetrics",
            "loki",
            "mimir",
            "otel",
            "pyroscope",
            "registry",
            "s3manager",
            "sidecar",
            "stress",
            "tempo",
            "yace",
        ).map { "com/rustyrazorblade/easydblab/configuration/$it/" }

    /** Root's manifest builders that sit directly in `configuration/`, so no package rule names them (M4). */
    val MANIFEST_BUILDER_CLASSES =
        listOf("PodNetworkSysctlPolicyBuilder").map { "com/rustyrazorblade/easydblab/configuration/$it" }

    /** Resource directories that only root may ship (M4). */
    val MANIFEST_RESOURCE_DIRS = listOf("k8s", "kits", "dashboards")

    /**
     * Root's packaged config resource directories under `configuration/`: observability, sidecar and
     * database config (M4). The EMR bootstrap's collector config (`configuration/emr/`) is not one: it
     * configures an AWS service, so its one source is `:target-aws`.
     */
    val CONFIG_RESOURCE_DIRS =
        listOf(
            "beyla",
            "grafana",
            "loki",
            "mimir",
            "otel",
            "pyroscope",
            "tempo",
            "yace",
            "compactor",
            "sidecar",
            "cassandra",
            "clickhouse",
        )

    /**
     * Each class entry (`a/b/Name.class`) whose top-level class name, or any package segment, holds a
     * provider token. A token matches case-insensitively in a package segment (`aws`, `s3`) and as a
     * capitalized word in a class name (`AwsThing`, `S3Store`), so `Breaks3Way` does not match.
     */
    fun providerNamed(entries: Collection<String>): List<String> =
        entries
            .filter { it.endsWith(".class") }
            .filterNot { entry -> AWS_EVENTS.any { domain -> entry == "$domain.class" || entry.startsWith("$domain\$") } }
            .filter { entry ->
                val segments = entry.removeSuffix(".class").split('/')
                val packageHit =
                    segments.dropLast(1).any { segment -> PROVIDER_TOKENS.any { segment.equals(it, ignoreCase = true) } }
                // The top-level name and each nested one: `Constants$AWS` is checked as `Constants` and `AWS`.
                val names = segments.last().split('$').filter { it.isNotEmpty() }
                packageHit ||
                    names.any { name -> (PROVIDER_TOKENS + ACRONYM_TOKENS).any { token -> capitalizedWord(token).containsMatchIn(name) } }
            }.sorted()

    /** Each resource entry that is a `k8s/`, `kits/`, `dashboards/` or packaged config resource. */
    fun manifestResources(entries: Collection<String>): List<String> =
        entries
            .filterNot { it.endsWith("/") || it.endsWith(".class") || it.startsWith("META-INF/") }
            .filter { entry ->
                val dirs = entry.split('/').dropLast(1)
                dirs.any { it in MANIFEST_RESOURCE_DIRS } ||
                    (dirs.contains("configuration") && dirs.any { it in CONFIG_RESOURCE_DIRS })
            }.sorted()

    /** The manifest builder packages and top-level builder classes that one class's constant pool strings name. */
    fun builderReferences(constantPoolStrings: Collection<String>): List<String> =
        (MANIFEST_BUILDER_PACKAGES + MANIFEST_BUILDER_CLASSES).filter { name -> constantPoolStrings.any { it.contains(name) } }

    // The token as a word of a CamelCase name: not followed by a lowercase letter.
    private fun capitalizedWord(token: String) = Regex("$token(?![a-z])")
}
