package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.commands.Init
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.configuration.ReservedDatastore

/** The owner and mode of one directory. */
data class DirectoryPermissions(
    val owner: String,
    val mode: String,
)

/**
 * The directories that a run of `mkdir -p`, `chown` and `chmod` steps leaves under [root], with the
 * owner and mode each one ends with. A `sudo mkdir` makes a directory `root:root` with mode `755`
 * (umask 022). Every other step is ignored. It lets a test compare what `setup_instance.sh` and
 * `cleanup --kit cassandra` make, without running either on a node.
 */
class DirectoryModel(
    private val root: String,
) {
    private val dirs = linkedMapOf<String, DirectoryPermissions>()

    /** Each directory, by its path relative to [root] (`""` for [root] itself). */
    val tree: Map<String, DirectoryPermissions>
        get() = dirs.mapKeys { (path, _) -> path.removePrefix(root).removePrefix("/") }

    /** Applies each step in order. */
    fun applyAll(steps: List<String>): DirectoryModel = apply { steps.forEach(::applyStep) }

    private fun applyStep(step: String) {
        val words = step.trim().removePrefix("sudo ").split(Regex("\\s+"))
        val recursive = "-R" in words
        val args = words.drop(1).filterNot { it.startsWith("-") }.map { it.trimEnd('/') }
        when (words.first()) {
            "mkdir" -> args.filter(::isUnderRoot).forEach(::mkdir)
            "chown" -> update(args.drop(1), recursive) { it.copy(owner = args.first()) }
            "chmod" -> update(args.drop(1), recursive) { it.copy(mode = args.first()) }
        }
    }

    private fun isUnderRoot(path: String) = path == root || path.startsWith("$root/")

    private fun mkdir(path: String) {
        generateSequence(path) { it.substringBeforeLast('/', "") }
            .takeWhile(::isUnderRoot)
            .toList()
            .asReversed()
            .forEach { dirs.putIfAbsent(it, DirectoryPermissions(Constants.Cassandra.ROOT_OWNER, "755")) }
    }

    private fun update(
        paths: List<String>,
        recursive: Boolean,
        change: (DirectoryPermissions) -> DirectoryPermissions,
    ) {
        paths.forEach { path ->
            dirs.keys
                .filter { it == path || (recursive && it.startsWith("$path/")) }
                .forEach { dirs[it] = change(dirs.getValue(it)) }
        }
    }

    companion object {
        /** Cassandra's data directory on a node. */
        val CASSANDRA_DATA_PATH = "${Constants.K8s.DB_MOUNT_PATH}/${ReservedDatastore.CASSANDRA.wireName}"

        /** What the packaged `setup_instance.sh` makes under [CASSANDRA_DATA_PATH]. */
        fun setupInstanceTree(): Map<String, DirectoryPermissions> {
            val script =
                requireNotNull(Init::class.java.getResource(Constants.Workspace.SETUP_INSTANCE_SCRIPT)) {
                    "setup_instance.sh is not on the classpath"
                }.readText()
            return DirectoryModel(CASSANDRA_DATA_PATH).applyAll(script.lines()).tree
        }
    }
}
