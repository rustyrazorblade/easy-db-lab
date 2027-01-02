package com.rustyrazorblade.easydblab.services

import com.charleskorn.kaml.PolymorphismStyle
import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.TemplateVariables
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass

/**
 * Declares how a kit's metrics reach the OTel collector.
 *
 * - [Scrape]: kit exposes a Prometheus endpoint; OTel DaemonSet scrapes it via hostPort
 * - [JavaAgent]: declarative — the JVM kit loads the OTel Java agent, which pushes OTLP to the
 *   collector on its node; no OTel ConfigMap changes. The jar is
 *   `/usr/local/otel/opentelemetry-javaagent.jar`, mounted from the host (baked into the base AMI).
 * - [HelmNative]: kit has built-in telemetry via helm values; no OTel config change needed
 */
@Serializable
sealed class KitMetrics {
    @Serializable
    @SerialName("scrape")
    data class Scrape(
        val port: Int,
        val path: String = "/metrics",
        val job: String = "",
        val username: String = "",
        @SerialName("pod-selector")
        val podSelector: String = "",
    ) : KitMetrics()

    @Serializable
    @SerialName("java-agent")
    data class JavaAgent(
        @SerialName("service-name")
        val serviceName: String,
    ) : KitMetrics()

    @Serializable
    @SerialName("helm-native")
    data object HelmNative : KitMetrics()
}

/**
 * A client endpoint a kit declares in `kit.yaml`: a port on the nodes of [nodeType].
 *
 * A NodePort endpoint answers on every node of its type, so it declares no [servingPodSelector]. An
 * endpoint served by a `hostPort` on one pod answers only on the node that runs that pod; it names
 * the pod with [servingPodSelector] (a label selector, `${KIT_NAME}` filled with the instance name), and
 * [KitEndpointHost] resolves the node from the running pod instead of the first node of the type.
 */
@Serializable
data class KitEndpoint(
    val name: String,
    @SerialName("node-type")
    val nodeType: String,
    val port: Int,
    val type: EndpointType,
    val scheme: String = "",
    val path: String = "",
    val database: String = "",
    @SerialName("pod-selector")
    val servingPodSelector: String = "",
    /** The CQL datacenter a `cql` endpoint's driver connects with; blank leaves `<P>_CQL_DATACENTER` out. */
    val datacenter: String = "",
) {
    @Serializable
    enum class EndpointType {
        @SerialName("http")
        HTTP,

        @SerialName("https")
        HTTPS,

        @SerialName("jdbc")
        JDBC,

        @SerialName("native")
        NATIVE,

        @SerialName("cql")
        CQL,

        @SerialName("postgresql")
        POSTGRESQL,

        @SerialName("mysql")
        MYSQL,

        @SerialName("kafka")
        KAFKA,

        @SerialName("opensearch")
        OPENSEARCH,
    }

    /**
     * True when one pod serves this endpoint on a `hostPort`, so only the node that runs that pod
     * answers; false for a NodePort endpoint, which every node of [nodeType] answers.
     */
    val servedByOnePod: Boolean get() = servingPodSelector.isNotBlank()

    /** [servingPodSelector] with `${KIT_NAME}` filled with the instance name [kitName]. */
    fun servingPodSelectorFor(kitName: String): String = withKitName(servingPodSelector, kitName)

    /**
     * Formats a connection URL for this endpoint using [ip] as the host address.
     *
     * [port] defaults to the endpoint's declared port; callers that tunnel the connection
     * through a loopback listener (e.g. the SOCKS TCP bridge) pass the listener's local port
     * so the URL points at the bridge instead of the private-IP authority.
     */
    fun formatUrl(
        ip: String,
        port: Int = this.port,
    ): String =
        when (type) {
            EndpointType.HTTP -> "http://$ip:$port$path"
            EndpointType.HTTPS -> "https://$ip:$port$path"
            EndpointType.JDBC -> "jdbc:$scheme://$ip:$port$path"
            EndpointType.NATIVE, EndpointType.CQL, EndpointType.KAFKA -> "$ip:$port"
            EndpointType.POSTGRESQL -> "postgresql://$ip:$port/$database"
            EndpointType.MYSQL -> "mysql://$ip:$port/$database"
            EndpointType.OPENSEARCH -> "${scheme.ifBlank { "http" }}://$ip:$port$path"
        }

    /**
     * Produces the `<prefix>_*` environment variables for this endpoint, served at [addresses], with
     * the target kit's [sqlCap]. The user variables come from the `sql` capability and are empty
     * without one. A `cql` endpoint lists every address; every other type uses the first. HTTPS has
     * no var convention and gives none. The `when` names every type, so a new type does not compile
     * until it states its variables. The names come from [EndpointVars].
     *
     * @throws IllegalArgumentException when [addresses] is empty
     */
    fun toVars(
        prefix: String,
        addresses: List<String>,
        sqlCap: KitCapability?,
    ): Map<String, String> {
        require(addresses.isNotEmpty()) { "Endpoint '$name' has no address to build vars for" }
        val ip = addresses.first()
        val sqlUser = sqlCap?.user.orEmpty()
        return when (type) {
            EndpointType.JDBC -> EndpointVars.jdbc(prefix, formatUrl(ip), sqlUser, sqlCap?.driverClass.orEmpty())
            EndpointType.POSTGRESQL -> EndpointVars.pg(prefix, ip, port, sqlUser, database)
            EndpointType.MYSQL -> EndpointVars.mysql(prefix, ip, port, sqlUser, database)
            EndpointType.HTTP -> EndpointVars.http(prefix, formatUrl(ip))
            EndpointType.NATIVE -> EndpointVars.native(prefix, ip, port, sqlUser, database)
            EndpointType.KAFKA -> EndpointVars.kafka(prefix, formatUrl(ip))
            EndpointType.CQL -> EndpointVars.cql(prefix, addresses, port, datacenter)
            EndpointType.OPENSEARCH -> EndpointVars.openSearch(prefix, formatUrl(ip), signing = "", region = "")
            EndpointType.HTTPS -> emptyMap()
        }
    }
}

@Serializable
data class KitRuntime(
    val type: RuntimeType,
    val release: String = "",
    val selector: String = "",
    val name: String = "",
    val namespace: String = Constants.K8s.NAMESPACE,
) {
    @Serializable
    enum class RuntimeType {
        @SerialName("helm")
        HELM,

        @SerialName("deployment")
        DEPLOYMENT,

        @SerialName("statefulset")
        STATEFULSET,

        @SerialName("pods")
        PODS,
    }

    companion object {
        /** The namespace a kit with [runtime] runs its pods in; the default namespace when it has none. */
        fun namespaceOf(runtime: KitRuntime?): String = runtime?.namespace ?: Constants.K8s.NAMESPACE
    }
}

/**
 * Declares the primary node pool a kit targets.
 * Used to validate cluster topology before install.
 */
@Serializable
enum class KitType {
    @SerialName("db")
    DB,

    @SerialName("app")
    APP,
}

/**
 * Declares a database capability for a kit, which causes a CLI command to be registered
 * automatically under the kit's subcommand group.
 *
 * Known types: "sql". Unknown [type] values are ignored during command registration —
 * the factory filters to recognised types via the [type] field. Using a flat data class
 * (rather than a sealed class with kaml polymorphism) allows unknown future types to be
 * parsed from kit.yaml without error.
 *
 * Example kit.yaml fragment:
 * ```yaml
 * capabilities:
 *   - type: sql
 *     user: easy-db-lab
 *     driver-class: com.facebook.presto.jdbc.PrestoDriver
 * ```
 */
@Serializable
data class KitCapability(
    val type: String = "",
    val user: String = "",
    @SerialName("driver-class") val driverClass: String = "",
) {
    /**
     * Returns the (commandName, description) pair for this capability, or null for a type that
     * registers no command (such as `temporal`, which only marks what the kit serves).
     * Both [KitInfo] and [KitRunnerCommandFactory] use this as the single source of truth
     * so display and registration stay in sync when new capability types are added.
     */
    fun commandEntry(kitName: String): Pair<String, String>? =
        when (type) {
            "sql" -> "sql" to "Execute SQL against $kitName"
            else -> null
        }
}

/**
 * Declares the CLI options available for a single kit command (script or lifecycle phase).
 *
 * Unlike top-level [KitConfig.args] which are persisted at install time, command args are
 * ephemeral — they apply only to the current invocation and override install-time values.
 */
@Serializable
data class KitCommandSpec(
    val description: String = "",
    val args: List<KitArgSpec> = emptyList(),
) {
    init {
        // The kit runner lays cluster-state variables over the environment, so a command arg
        // with one of their names would be silently replaced by the cluster value.
        val reserved = args.firstOrNull { it.variable in TemplateVariables.RESERVED_NAMES }
        require(reserved == null) {
            "Kit command arg '${reserved?.flag}' uses the variable ${reserved?.variable}, which the cluster defines; choose another name"
        }
    }
}

@Serializable
data class KitConfig(
    val name: String,
    val description: String = "",
    val version: String = "",
    @SerialName("collision-check")
    val collisionCheck: CollisionCheck = CollisionCheck.NONE,
    val dashboards: List<DashboardRef> = emptyList(),
    val args: List<KitArgSpec> = emptyList(),
    val metrics: List<KitMetrics> = emptyList(),
    val endpoints: List<KitEndpoint> = emptyList(),
    val runtime: KitRuntime? = null,
    val install: List<InstallStep> = emptyList(),
    val start: List<InstallStep> = emptyList(),
    val stop: List<InstallStep> = emptyList(),
    val uninstall: List<InstallStep> = emptyList(),
    val backup: List<InstallStep> = emptyList(),
    val restore: List<InstallStep> = emptyList(),
    val hooks: KitHooks? = null,
    val type: KitType? = null,
    val capabilities: List<KitCapability> = emptyList(),
    val commands: Map<String, KitCommandSpec> = emptyMap(),
) {
    init {
        // resolved-args.env stores one KEY=VALUE per line, so a newline-joined value would corrupt it.
        val repeatableInstallArg = args.firstOrNull { it.repeatable }
        require(repeatableInstallArg == null) {
            "Kit arg '${repeatableInstallArg?.flag}' is a top-level install arg and cannot be repeatable; declare it under commands"
        }
        requireValidKitRefPrefixes()
    }

    /** The namespace the kit's pods run in: its runtime's, or the default namespace without a runtime. */
    val namespace: String get() = KitRuntime.namespaceOf(runtime)

    /** Every `kit-ref` arg, in declaration order. Each injects its target's vars under its own prefix. */
    val kitRefArgs: List<KitArgSpec> get() = args.filter { it.type == KitArgSpec.ArgType.KIT_REF }

    /** The kit-ref arg whose prefix is the default, which names the instance directory; null when there is none. */
    val targetPrefixedKitRefArg: KitArgSpec? get() = kitRefArgs.firstOrNull { it.prefix == Constants.Kit.DEFAULT_KIT_REF_PREFIX }
    val extensionArg: KitArgSpec? get() = args.firstOrNull { it.type == KitArgSpec.ArgType.EXTENSION }

    fun stepsForPhase(phaseName: String): List<InstallStep> =
        when (phaseName) {
            Constants.Kit.PHASE_INSTALL -> install
            Constants.Kit.PHASE_START -> start
            Constants.Kit.PHASE_STOP -> stop
            Constants.Kit.PHASE_UNINSTALL -> uninstall
            Constants.Kit.PHASE_BACKUP -> backup
            Constants.Kit.PHASE_RESTORE -> restore
            // Return an empty list for unknown phases (e.g., script-only phases like
            // 'update-catalogs'). The kit phase runner falls through to the kit's bin/ script when
            // the typed step list is empty. We previously threw here, but that was
            // undocumented behavior that broke any script-only phase not in this fixed list.
            else -> emptyList()
        }

    /**
     * Refuses kit-ref prefixes that would collide: a prefix not of the form `[A-Z][A-Z0-9]*`, one the
     * kit runner already uses ([Constants.Kit.RESERVED_KIT_REF_PREFIXES]), or one two kit-ref args share.
     * Two args with the default prefix are a shared prefix too, so at most one names the instance.
     */
    private fun requireValidKitRefPrefixes() {
        kitRefArgs.forEach { arg ->
            require(Constants.Kit.KIT_REF_PREFIX_PATTERN.matches(arg.prefix)) {
                "Kit-ref arg '${arg.flag}' has prefix '${arg.prefix}': use an upper-case letter, then upper-case letters and digits"
            }
            require(arg.prefix !in Constants.Kit.RESERVED_KIT_REF_PREFIXES) {
                "Kit-ref arg '${arg.flag}' has prefix '${arg.prefix}', which the kit runner uses; choose another prefix"
            }
        }
        val shared = kitRefArgs.groupBy { it.prefix }.filterValues { it.size > 1 }
        require(shared.isEmpty()) {
            shared.entries.joinToString("; ") { (prefix, specs) ->
                "Kit-ref args ${specs.joinToString(", ") { "'${it.flag}'" }} share the prefix '$prefix'; each needs its own"
            }
        }
    }
}

/**
 * A dashboard a kit installs into its Grafana folder after `start`. A dashboard with an
 * [extension] is installed only by the instance created with that extension (postgres-duckdb
 * installs `duckdb.json`, not PostGIS's); one with none is installed by every instance.
 */
@Serializable
data class DashboardRef(
    val path: String,
    val name: String = "",
    val extension: String = "",
)

@Serializable
data class KitHook(
    val script: String,
    val workloads: List<String> = emptyList(),
)

@Serializable
data class KitHooks(
    @SerialName("post-workload-start")
    val postWorkloadStart: KitHook? = null,
    @SerialName("post-workload-stop")
    val postWorkloadStop: KitHook? = null,
)

/**
 * One CLI option a kit declares, at install time ([KitConfig.args]) or for one command
 * ([KitCommandSpec.args]). Its value reaches the kit's scripts as the environment variable
 * [variable].
 *
 * A [ArgType.BOOLEAN] arg takes an optional value: a bare `--flag` means `true`, and
 * `--flag false` or `--flag=false` turns it off, so `--help` shows it as `--flag[=<value>]`.
 *
 * A [ArgType.KIT_REF] arg names another installed kit. [capability] and [endpoints] state what
 * that target must declare; `kit install` refuses a target that lacks either
 * ([com.rustyrazorblade.easydblab.commands.install.KitRefTargetValidator]).
 *
 * A [repeatable] string command arg takes its flag any number of times and holds every value
 * in order, one per line.
 */
@Serializable
data class KitArgSpec(
    val flag: String,
    val variable: String,
    val description: String = "",
    val required: Boolean = false,
    val type: ArgType = ArgType.STRING,
    val default: String = "",
    val capability: String = "",
    /** Endpoint types a kit-ref target must declare, for example `[native, http]`. */
    val endpoints: List<KitEndpoint.EndpointType> = emptyList(),
    val repeatable: Boolean = false,
    /**
     * The variable prefix of a kit-ref arg: its target's vars are `<prefix>_*`. Only the arg whose
     * prefix is [Constants.Kit.DEFAULT_KIT_REF_PREFIX] names the instance directory.
     */
    val prefix: String = Constants.Kit.DEFAULT_KIT_REF_PREFIX,
    /** How a kit-ref target must match [endpoints]: every type, or at least one. */
    @SerialName("endpoint-match")
    val endpointMatch: EndpointMatch = EndpointMatch.ALL,
) {
    init {
        require(!repeatable || type == ArgType.STRING) {
            "Kit arg '$flag' is repeatable, but only a string arg can repeat (it is ${type.name.lowercase()})"
        }
    }

    /**
     * The value placeholder `--help` and `commands` show for this arg, from its variable name
     * (`NUM_RECORDS` becomes `<num-records>`). A boolean flag shows it as optional,
     * `--flag[=<value>]`.
     */
    val paramLabel: String get() = "<${variable.lowercase().replace('_', '-')}>"

    @Serializable
    enum class ArgType {
        @SerialName("string")
        STRING,

        @SerialName("boolean")
        BOOLEAN,

        @SerialName("float")
        FLOAT,

        @SerialName("int")
        INT,

        @SerialName("kit-ref")
        KIT_REF,

        @SerialName("extension")
        EXTENSION,
    }

    /** How a kit-ref target must match a kit-ref arg's [endpoints] list. */
    @Serializable
    enum class EndpointMatch {
        /** The target declares every listed endpoint type. */
        @SerialName("all")
        ALL,

        /** The target declares at least one listed endpoint type. */
        @SerialName("any")
        ANY,
    }
}

private val installStepModule =
    SerializersModule {
        polymorphic(InstallStep::class) {
            subclass(InstallStep.HelmRepo::class)
            subclass(InstallStep.Helm::class)
            subclass(InstallStep.HelmUninstall::class)
            subclass(InstallStep.Namespace::class)
            subclass(InstallStep.Manifest::class)
            subclass(InstallStep.ManifestUrl::class)
            subclass(InstallStep.Kustomize::class)
            subclass(InstallStep.Wait::class)
            subclass(InstallStep.Delete::class)
            subclass(InstallStep.PlatformPvs::class)
            subclass(InstallStep.PlatformPvsDelete::class)
            subclass(InstallStep.ConfigMap::class)
            subclass(InstallStep.Label::class)
            subclass(InstallStep.Exec::class)
            subclass(InstallStep.Shell::class)
            subclass(InstallStep.StoreAbsent::class)
        }
    }

internal val installConfigYaml =
    Yaml(
        serializersModule = installStepModule,
        configuration =
            YamlConfiguration(
                polymorphismStyle = PolymorphismStyle.Property,
                polymorphismPropertyName = "type",
            ),
    )
