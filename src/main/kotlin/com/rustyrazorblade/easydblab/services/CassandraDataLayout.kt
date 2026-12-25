package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants

/**
 * A directory inside Cassandra's data directory, at the relative [path], with the [owner] and
 * [mode] node setup gives it.
 */
data class CassandraDataDir(
    val path: String,
    val owner: String,
    val mode: String,
)

/**
 * The directories `setup_instance.sh` makes inside Cassandra's data directory, with their owner and
 * mode. `cleanup --kit cassandra` empties the data directory and makes these again from this list.
 * The script is a plain shell resource that cannot read it, so `CassandraDataLayoutTest` fails
 * when the script and this list differ.
 */
object CassandraDataLayout {
    private val cassandraDir = { path: String ->
        CassandraDataDir(path, Constants.Cassandra.DATA_DIR_OWNER, Constants.Cassandra.DATA_DIR_MODE)
    }

    /** Every directory below the data directory, parents before children. */
    val subdirectories: List<CassandraDataDir> =
        listOf(
            cassandraDir(Constants.Cassandra.LOGS_DIR_NAME),
            CassandraDataDir("artifacts", Constants.Cassandra.DATA_DIR_OWNER, Constants.Cassandra.SHARED_DIR_MODE),
            cassandraDir("import"),
            cassandraDir("${Constants.Cassandra.LOGS_DIR_NAME}/sidecar"),
            cassandraDir("saved_caches"),
            cassandraDir("profiles"),
            CassandraDataDir("stress", Constants.Cassandra.STRESS_DIR_OWNER, Constants.Cassandra.DATA_DIR_MODE),
            CassandraDataDir("tmp", Constants.Cassandra.ROOT_OWNER, Constants.Cassandra.SHARED_DIR_MODE),
        )

    /**
     * The shell script that empties [dataPath] and makes its layout again. Neither [dataPath] nor
     * its `logs` directory is ever deleted: the otel-collector holds `logs` as a hostPath mount, so a
     * deleted one leaves a running collector on the old inode, and a restarted collector makes it
     * again owned by root.
     *
     * The restore steps run even when a delete step fails (a busy file, say), so the directories
     * are never left owned by root. The script then exits with the delete's status, so the command
     * still fails; with no delete failure it exits with the restore's status.
     */
    fun cleanupScript(dataPath: String): String =
        "{ ${deleteSteps(dataPath).joinToString(" && ")}; }; deleted=\$?; " +
            "${restoreSteps(dataPath).joinToString(" && ")}; restored=\$?; " +
            "if [ \"\$deleted\" -ne 0 ]; then exit \"\$deleted\"; fi; exit \"\$restored\""

    /** The steps that delete everything below [dataPath] and below its `logs` directory. */
    private fun deleteSteps(dataPath: String): List<String> {
        val logs = Constants.Cassandra.LOGS_DIR_NAME
        val logsPath = "$dataPath/$logs"
        return listOf(
            "sudo mkdir -p $logsPath",
            "sudo find $dataPath -mindepth 1 -maxdepth 1 ! -name $logs -exec rm -rf {} +",
            "sudo find $logsPath -mindepth 1 -delete",
        )
    }

    /** The steps that give [dataPath] and every one of [subdirectories] their owner and mode. */
    private fun restoreSteps(dataPath: String): List<String> =
        listOf(
            "sudo chown ${Constants.Cassandra.DATA_DIR_OWNER} $dataPath",
            "sudo chmod ${Constants.Cassandra.DATA_DIR_MODE} $dataPath",
        ) +
            subdirectories.flatMap { dir ->
                val path = "$dataPath/${dir.path}"
                listOf("sudo mkdir -p $path", "sudo chown ${dir.owner} $path", "sudo chmod ${dir.mode} $path")
            }
}
