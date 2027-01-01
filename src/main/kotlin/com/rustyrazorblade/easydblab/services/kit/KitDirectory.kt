package com.rustyrazorblade.easydblab.services.kit

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.deleteWithoutFollowingLinks
import com.rustyrazorblade.easydblab.services.KitConfig
import com.rustyrazorblade.easydblab.services.installConfigYaml
import java.io.File

/**
 * An installed kit on disk: its name and the workspace directory `kit install` wrote. It is the
 * one owner of the kit's files, so a phase reads its `kit.yaml`, resolved args and `bin/` scripts
 * in one way.
 */
class KitDirectory(
    val name: String,
    val dir: File,
) {
    /** The kit's `kit.yaml`, or null when it has none (a script-only kit). */
    fun config(): KitConfig? {
        val configYaml = File(dir, Constants.Kit.CONFIG_FILE)
        if (!configYaml.isFile) return null
        return installConfigYaml.decodeFromString(KitConfig.serializer(), configYaml.readText())
    }

    /** The arg values `kit install` resolved, read from the file at each call. */
    fun resolvedArgs(): Map<String, String> = ResolvedArgsFile.read(dir)

    /** The `bin/` script for [phase]: `<phase>.sh`, or an executable `<phase>`; null when there is none. */
    fun script(phase: String): File? {
        val binDir = File(dir, "bin")
        if (!binDir.isDirectory) return null
        val withSuffix = File(binDir, "$phase.sh")
        if (withSuffix.isFile) return withSuffix
        val bare = File(binDir, phase)
        if (bare.isFile && bare.canExecute()) return bare
        return null
    }

    /** True when the kit declares [phase] as typed steps in [config] or ships a script for it. */
    fun hasPhase(
        config: KitConfig,
        phase: String,
    ): Boolean = config.stepsForPhase(phase).isNotEmpty() || script(phase) != null

    /** Deletes the kit directory without following links; a directory already gone is a no-op. */
    fun deleteTree() = dir.deleteWithoutFollowingLinks()
}

/**
 * The `kit-resolved-args.env` file: the arg values `kit install` resolved, one `KEY=VALUE` per
 * line, which later phases read so they use what the user passed at install time, not the kit
 * defaults. This object is the one owner of the format.
 */
object ResolvedArgsFile {
    /**
     * Reads the file in [dir]. Returns an empty map when it does not exist (a kit installed
     * before the file was written). Blank lines and `#` comments are skipped.
     */
    fun read(dir: File): Map<String, String> {
        val file = File(dir, Constants.Kit.RESOLVED_ARGS_FILE)
        if (!file.isFile) return emptyMap()
        return file
            .readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .associate { line ->
                val idx = line.indexOf('=')
                if (idx < 0) line to "" else line.substring(0, idx) to line.substring(idx + 1)
            }
    }

    /**
     * Writes [values] into [dir]. A value with a line break would corrupt the file and inject a
     * second entry, so it is refused.
     */
    fun write(
        dir: File,
        values: Map<String, String>,
    ) {
        values.entries.firstOrNull { (_, v) -> '\n' in v || '\r' in v }?.let { (k, _) ->
            throw IllegalArgumentException("Install arg value for $k contains a line break")
        }
        File(dir, Constants.Kit.RESOLVED_ARGS_FILE).writeText(
            values.entries.joinToString("\n") { (k, v) -> "$k=$v" } + "\n",
        )
    }
}
