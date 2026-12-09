package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.common.Constants
import io.github.resilience4j.retry.Retry
import io.github.resilience4j.retry.RetryConfig
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.SerializersModuleBuilder
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.reflect.KClass

/**
 * Manages persistence of ClusterState to/from disk.
 *
 * This separates the data (ClusterState) from persistence concerns,
 * making ClusterState a pure data class that's easier to test.
 *
 * Several commands can run in one workspace at once (`spark init` while `opensearch start` runs),
 * each with its own copy of the state. None of them writes its whole copy back. A change goes
 * through [update], which reads the file again under an exclusive lock on
 * [Constants.ClusterStateFile.LOCK_FILE], applies only that change to what it read, and renames the
 * result into place, so no command loses a change another one saved. A long command holds the
 * lock only for that read, apply and rename, never while it works. A JVM cannot take a second lock
 * on a file it has locked already, so the threads of one process also take turns on [localLock]
 * first. Readers ([load]) take no lock: the rename gives them a whole file.
 *
 * @param stateFile The workspace's `state.json`; `ConfigurationModule` binds it from [com.rustyrazorblade.easydblab.common.Context.workspaceFile].
 * @param format the target serializers and the legacy read; root supplies it, so this class names
 *   no target
 * @param lockTimeout how long a change waits for another process to release the lock file
 */
class ClusterStateManager(
    private val stateFile: File,
    private val format: ClusterStateFormat,
    private val lockTimeout: Duration = Constants.ClusterStateFile.LOCK_TIMEOUT,
) {
    private val lockFile = File(stateFile.absoluteFile.parentFile, Constants.ClusterStateFile.LOCK_FILE)

    /**
     * Writes every field, defaults and nulls included, so `jq` readers always find their key. Reading
     * ignores a key the class does not have, such as the derived values (`allInstanceIds`,
     * `controlHost`, `isInfrastructureUp`, `isRunningCassandra`) that releases before kotlinx wrote.
     * The fixtures `ClusterStateGoldenTest` checks are the contract for the keys this writes.
     *
     * Reading is strict on purpose. An explicit `null` on a field that cannot be null, or an
     * unknown enum value, fails the load and names the field. No release wrote either; only a hand
     * edit does, and a silent default (a mistyped `cni` read as Cilium) would be worse. A `type` no
     * target registered fails the load and names the type.
     */
    private val json =
        Json {
            serializersModule =
                SerializersModule {
                    include(format.serializers)
                    TARGET_BASES.forEach { it.registerMissingType(this) }
                }
            classDiscriminator = TYPE_FIELD
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = true
        }

    /** The `type` each target-owned field may record, by its parent field and its name: every registered subclass. */
    private val targetTypes: Map<Pair<String, String>, Set<String>> =
        mapOf(
            (TARGET_FIELD to LOCATION_FIELD) to UnknownType.knownTypes(format.serializers, Location::class),
            (TARGET_FIELD to INFRASTRUCTURE_FIELD) to UnknownType.knownTypes(format.serializers, Infrastructure::class),
            (INIT_CONFIG_FIELD to TARGET_FIELD) to UnknownType.knownTypes(format.serializers, TargetInitConfig::class),
        )

    /**
     * Load cluster state from the configured file.
     *
     * A saved [InitConfig] that records no `cni` predates Cilium, so its cluster runs Flannel. The
     * missing field is read as [CniMode.Flannel] rather than filled from the constructor default
     * ([CniMode.Cilium]), which would render Cilium scrape jobs on a Flannel cluster.
     *
     * A state from before [ClusterState.networkMode] records `tailscaleActive` instead: `true` reads
     * as [NetworkMode.Tailscale], `false` or no field as [NetworkMode.Socks], and any other value
     * fails. When `networkMode` is present, a `tailscaleActive` beside it is ignored. Loading writes
     * nothing; the next [update] writes `networkMode` and no `tailscaleActive`, which the class no
     * longer has.
     *
     * A state with no `target` predates [Target] and goes through [ClusterStateFormat.legacyRead]
     * first; loading still writes nothing.
     *
     * @throws IllegalStateException if the file does not exist, naming its absolute path, or if the
     *   cluster name breaks [Constants.Observability.CLUSTER_NAME_PATTERN]
     * @throws SerializationException if the file is not a JSON object, does not decode as a
     *   [ClusterState], records an unknown `networkMode`, or records a `type` no target registered or
     *   no `type` at all; the message names the file's absolute path and the field, for `networkMode`
     *   the value and the known ones, and for a `type` the type and the known types
     */
    fun load(): ClusterState = loadOrFail { path, e -> SerializationException("Cannot parse the cluster state at $path: ${e.message}", e) }

    /** [load], failing with [failure] of the file's absolute path and the cause when the file does not decode. */
    private fun loadOrFail(failure: (String, SerializationException) -> Exception): ClusterState {
        requireStateFile()
        val state =
            try {
                decode(stateFile.readText())
            } catch (e: SerializationException) {
                throw failure(stateFile.absolutePath, e)
            }
        // The name flows raw into config files, Loki index file names, S3 keys and labels; a
        // hand-edited or pre-rule state must not reach any of them.
        check(CLUSTER_NAME.matches(state.name)) {
            "Invalid cluster name '${state.name}' in state.json: a cluster name must match " +
                Constants.Observability.CLUSTER_NAME_PATTERN
        }
        return state
    }

    /**
     * Writes [state] as the whole cluster state, replacing whatever the file holds.
     *
     * Only a command that sets a workspace's whole state uses this: `init`, and a VPC restore, which
     * writes the backed-up state it checked (or the bootstrap state when the backup holds none). Every
     * other change goes through [update], which keeps
     * the changes other commands saved after this one loaded the state.
     *
     * @throws IOException when another process holds the lock for longer than
     *   [Constants.ClusterStateFile.LOCK_TIMEOUT]
     */
    fun replace(state: ClusterState) = locked { write(state) }

    /**
     * Applies [change] to the cluster state as it is on disk now, and saves the result.
     *
     * Under the lock this reads `state.json` again, applies [change] to that fresh copy, and renames
     * the new file into place, so a change another command saved after this one loaded the state is
     * kept. [change] must set only what this command changed, as a function of the state it is given,
     * and must be quick: the lock is held while it runs.
     *
     * @return the state as saved
     * @throws IllegalStateException when there is no state file, when the saved cluster name breaks
     *   the rule [load] checks, or when called from inside another update on the same thread
     * @throws IOException when the state file cannot be read or parsed, or when another process holds
     *   the lock for longer than [Constants.ClusterStateFile.LOCK_TIMEOUT]; nothing is written then
     */
    fun update(change: (ClusterState) -> Unit): ClusterState =
        locked {
            requireStateFile()
            val fresh = loadForUpdate()
            change(fresh)
            write(fresh)
            fresh
        }

    /**
     * Check if the state file exists.
     */
    fun exists(): Boolean = stateFile.exists()

    /**
     * Atomically increment the stress job counter and return the new value.
     * Used for unique job naming and port assignment.
     */
    fun incrementStressJobCounter(): Int =
        update {
            it.stressJobCounter++
            it.lastAccessedAt = Instant.now()
        }.stressJobCounter

    /** Adds [name] to the running kits, keeping every other change on disk. */
    fun addRunningWorkload(name: String) {
        update {
            it.runningKits = it.runningKits + name
            it.lastAccessedAt = Instant.now()
        }
    }

    /** Removes [name] from the running kits, keeping every other change on disk. */
    fun removeRunningWorkload(name: String) {
        update {
            it.runningKits = it.runningKits - name
            it.lastAccessedAt = Instant.now()
        }
    }

    /** Fails, naming the absolute path of the state file, when the workspace has no `state.json`. */
    private fun requireStateFile() =
        check(stateFile.exists()) {
            "No cluster state at ${stateFile.absolutePath}. Run the command from the cluster's workspace, " +
                "or run 'init' there first."
        }

    private fun loadForUpdate(): ClusterState =
        loadOrFail { path, e -> IOException("Cannot parse the cluster state at $path, so nothing was saved: ${e.message}", e) }

    /** The [ClusterState] in [text], after the legacy-key migrations. */
    private fun decode(text: String): ClusterState {
        val tree =
            json.parseToJsonElement(text) as? JsonObject
                ?: throw SerializationException("the file does not hold a JSON object")
        val migrated = format.legacyRead.migrate(migrateNetworkMode(migrateCni(tree)))
        failOnUnknownTargetType(migrated)
        return json.decodeFromJsonElement(ClusterState.serializer(), migrated)
    }

    /**
     * Fails when [tree]'s `target.location`, `target.infrastructure` or `initConfig.target` names a
     * `type` no target registers, such as one a newer release wrote, naming the field, the type and
     * the known types. A `type` that is not a string, such as `5`, is shown as its JSON text. It reads
     * the tree before the decode, so the message does not depend on where the decoder would stop. A
     * missing or `null` `type` is left for the decode, whose default deserializer reports it.
     */
    private fun failOnUnknownTargetType(tree: JsonObject) {
        targetTypes.forEach { (path, known) ->
            val (parent, field) = path
            val value = (tree[parent] as? JsonObject)?.get(field) as? JsonObject
            val type = value?.get(TYPE_FIELD)?.takeIf { it != JsonNull } ?: return@forEach
            val name = (type as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (name == null || name !in known) {
                val shown = name?.let { "'$it'" } ?: type.toString()
                throw SerializationException("cannot read $parent.$field: " + UnknownType.sentence("target type", shown, known))
            }
        }
    }

    /**
     * Writes [state] to a temp file in the same directory, which is then renamed over the state file
     * in one atomic step, so a reader sees the old file or the new one, never a half-written one. The
     * temp file takes the state file's permissions, or those of any new file when there is none yet,
     * so a write never changes them.
     */
    private fun write(state: ClusterState) {
        val target = stateFile.absoluteFile.toPath()
        val temp = Files.createFile(target.resolveSibling("${target.fileName}.${UUID.randomUUID()}.tmp"))
        try {
            if (Files.exists(target) && "posix" in target.fileSystem.supportedFileAttributeViews()) {
                Files.setPosixFilePermissions(temp, Files.getPosixFilePermissions(target))
            }
            Files.writeString(temp, json.encodeToString(ClusterState.serializer(), state) + "\n")
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    /**
     * Runs [block] while this thread holds [localLock] and this process holds the lock file. A nested
     * call fails at once with a clear message, rather than with an `OverlappingFileLockException`
     * from inside the file channel.
     */
    private fun <T> locked(block: () -> T): T {
        check(!localLock.isHeldByCurrentThread) {
            "A cluster state update ran inside another update; apply both changes in one update"
        }
        return localLock.withLock {
            FileChannel.open(lockFile.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
                acquire(channel).use { block() }
            }
        }
    }

    /** Takes the exclusive lock on [channel], trying again until [lockTimeout] passes. */
    private fun acquire(channel: FileChannel): FileLock {
        val interval = Constants.ClusterStateFile.LOCK_RETRY_INTERVAL
        val timeout = lockTimeout
        val config =
            RetryConfig
                .custom<FileLock?>()
                .maxAttempts((timeout.toMillis() / interval.toMillis()).toInt() + 1)
                .waitDuration(interval)
                .retryOnResult { it == null }
                .build()
        return Retry.of("cluster-state-lock", config).executeSupplier { channel.tryLock() }
            ?: throw IOException(
                "Another easy-db-lab command held ${lockFile.absolutePath} for more than ${timeout.toMillis()}ms, " +
                    "so the cluster state was not changed. Run the command again once the other one is done.",
            )
    }

    /** [tree] with `initConfig.cni` set to [CniMode.Flannel] when an `initConfig` object records no CNI. */
    private fun migrateCni(tree: JsonObject): JsonObject {
        val initConfig = tree[INIT_CONFIG_FIELD] as? JsonObject
        if (initConfig == null || CNI_FIELD in initConfig) return tree
        val withCni = JsonObject(initConfig + (CNI_FIELD to JsonPrimitive(CniMode.Flannel.name)))
        return JsonObject(tree + (INIT_CONFIG_FIELD to withCni))
    }

    /**
     * [tree] with a known `networkMode` and no `tailscaleActive`: an absent mode is taken from the old
     * boolean, and an unknown one, an explicit `null` included, fails the load.
     */
    private fun migrateNetworkMode(tree: JsonObject): JsonObject {
        val migrated = tree - LEGACY_TAILSCALE_FIELD
        val recorded =
            migrated[NETWORK_MODE_FIELD]
                ?: return JsonObject(migrated + (NETWORK_MODE_FIELD to JsonPrimitive(legacyMode(tree[LEGACY_TAILSCALE_FIELD]).id)))
        val id = (recorded as? JsonPrimitive)?.content ?: recorded.toString()
        NetworkMode.fromId(id)
            ?: throw SerializationException("Unknown $NETWORK_MODE_FIELD '$id': the known values are ${NetworkMode.knownIds}")
        return JsonObject(migrated)
    }

    /**
     * The mode an old state's `tailscaleActive` records: `true` is [NetworkMode.Tailscale], and `false`
     * or no field is [NetworkMode.Socks]. Any other value fails the load rather than read as `false`.
     */
    private fun legacyMode(flag: JsonElement?): NetworkMode {
        if (flag == null) return NetworkMode.Socks
        val tailscale =
            (flag as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
                ?: throw SerializationException("$LEGACY_TAILSCALE_FIELD '$flag' is not true or false")
        return if (tailscale) NetworkMode.Tailscale else NetworkMode.Socks
    }

    /**
     * A target-owned base class that the cluster state records, and the words a failed load uses for
     * it. The manager gives each one a default deserializer that reports a missing `type`.
     */
    internal class TargetBase<T : Any>(
        val base: KClass<T>,
        private val kind: String,
    ) {
        /**
         * Adds the default deserializer that fails the load naming the [kind] of value that records no
         * `type`. The decode reaches it only then, because `failOnUnknownTargetType` has already failed
         * on every other `type` that no target registers.
         */
        fun registerMissingType(builder: SerializersModuleBuilder) =
            builder.polymorphicDefaultDeserializer(base) { throw SerializationException("the $kind records no '$TYPE_FIELD'") }
    }

    internal companion object {
        /** The discriminator that names the target subclass of a [Location], [Infrastructure] or [TargetInitConfig]. */
        const val TYPE_FIELD = "type"

        /** Every [TargetBase]; [TargetPlugins] claims their default deserializers for the core. */
        val TARGET_BASES: List<TargetBase<*>> =
            listOf(
                TargetBase(Location::class, "location"),
                TargetBase(Infrastructure::class, "infrastructure"),
                TargetBase(TargetInitConfig::class, "init settings"),
            )

        /** The [ClusterState] field that records the [Target]. */
        const val TARGET_FIELD = "target"

        /** The [Target] field that records the [Location]. */
        const val LOCATION_FIELD = "location"

        /** The [Target] field that records the [Infrastructure]. */
        const val INFRASTRUCTURE_FIELD = "infrastructure"

        /** The [ClusterState] field that records the [InitConfig]. */
        const val INIT_CONFIG_FIELD = "initConfig"

        /** The [InitConfig] field that records the cluster's CNI. */
        const val CNI_FIELD = "cni"

        /** The [ClusterState] field that records the network mode. */
        const val NETWORK_MODE_FIELD = "networkMode"

        /** The boolean that recorded Tailscale before [NETWORK_MODE_FIELD]; read only from old states. */
        const val LEGACY_TAILSCALE_FIELD = "tailscaleActive"

        /** A cluster name [load] accepts. */
        val CLUSTER_NAME = Regex(Constants.Observability.CLUSTER_NAME_PATTERN)

        /** Taken before the file lock, by every thread of this JVM, for every workspace. */
        val localLock = ReentrantLock()
    }
}

/**
 * Applies [change] to the state on disk ([ClusterStateManager.update]) and then to [local], the
 * caller's own copy, so the code after it reads its own change. The copy on disk also keeps every
 * change another command saved; [local] does not gain those. [change] runs twice, once on each
 * copy, so it must set values (`it.dataBucket = name`), not step them (`it.counter++`).
 */
fun ClusterStateManager.update(
    local: ClusterState,
    change: (ClusterState) -> Unit,
) {
    update(change)
    change(local)
}
