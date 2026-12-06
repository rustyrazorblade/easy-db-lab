package com.rustyrazorblade.easydblab.commands.cassandra

import com.fasterxml.jackson.databind.node.ObjectNode
import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.annotations.RequireSSHKey
import com.rustyrazorblade.easydblab.commands.CommandYaml
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.commands.mixins.HostsMixin
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.Version
import com.rustyrazorblade.easydblab.configuration.ServerType
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.services.CommandExecutor
import com.rustyrazorblade.easydblab.services.HostOperationsService
import org.koin.core.component.inject
import picocli.CommandLine.Command
import picocli.CommandLine.Mixin
import picocli.CommandLine.Option
import picocli.CommandLine.Parameters
import java.io.File
import java.nio.file.Files
import kotlin.io.path.deleteExisting

/**
 * Upload the cassandra.yaml fragment to all nodes and apply to cassandra.yaml.
 */
@RequireProfileSetup
@RequireSSHKey
@Command(
    name = "update-config",
    aliases = ["uc"],
    description = ["Upload the cassandra.yaml fragment to all nodes and apply to cassandra.yaml"],
)
class UpdateConfig : PicoBaseCommand() {
    private val hostOperationsService: HostOperationsService by inject()
    private val commandExecutor: CommandExecutor by inject()

    @Mixin
    var hosts = HostsMixin()

    @Parameters(
        arity = "0..1",
        description = ["Patch file to upload (default: the workspace's ${Constants.ConfigPaths.CASSANDRA_PATCH_FILE})"],
    )
    var file: String? = null

    /** A typed path is the user's, as typed; with none, the workspace's patch file. */
    private val patchFile: File
        get() = file?.let(::File) ?: context.workspaceFile(Constants.ConfigPaths.CASSANDRA_PATCH_FILE)

    @Option(names = ["--version"], description = ["Version to upload, default is current"])
    var version = "current"

    @Option(names = ["--restart", "-r"], description = ["Restart cassandra after patching"])
    var restart = false

    /**
     * Each targeted host's version, after checking that the config directory of every one of them is
     * in the workspace. Every host is checked before any is changed: a missing directory used to
     * surface only after the patch had been applied, as a bare "Local directory does not exist", and
     * on a multi-host run it left the hosts before it patched and the rest not.
     */
    private fun versionsWithLocalConfig(): Map<String, Version> {
        val versions =
            hostOperationsService
                .filteredHosts(clusterState.hosts, ServerType.Database, hosts.hostList)
                .associate { it.alias to remoteOps.getRemoteVersion(it.toHost(), version) }
        require(versions.isNotEmpty()) { "No ${ServerType.Database.serverType} host matches --hosts '${hosts.hostList}'" }
        val unversioned = versions.filterValues { it.versionString.isBlank() }.keys
        require(unversioned.isEmpty()) { Version.noActiveVersionMessage(unversioned) }
        val missing = versions.filterValues { !context.workspaceFile(it.versionString).isDirectory }
        check(missing.isEmpty()) {
            "No local config directory for " +
                missing.entries.joinToString("; ") { (alias, v) -> "${v.versionString}, the version $alias runs" } +
                ". Create it with: easy-db-lab cassandra download-config --hosts ${missing.keys.joinToString(",")}"
        }
        return versions
    }

    override fun execute() {
        val versions = versionsWithLocalConfig()
        val patch = patchFile
        // The node always gets the fixed name: a typed local name means nothing there, and it would
        // reach the remote patch-config command unquoted.
        val remotePatch = Constants.ConfigPaths.CASSANDRA_PATCH_FILE

        // upload the patch file
        hostOperationsService.withHosts(clusterState.hosts, ServerType.Database, hosts.hostList) { host ->
            val it = host.toHost()
            val resolvedVersion = versions.getValue(it.alias)

            eventBus.emit(Event.Cassandra.ConfigFileUploading(remotePatch, it.alias))

            val yaml = patch.inputStream().use { stream -> CommandYaml.mapper.readTree(stream) }
            (yaml as ObjectNode)
                .put("listen_address", it.private)
                .put("rpc_address", it.private)
                .put("broadcast_rpc_address", it.private)

            eventBus.emit(Event.Cassandra.ConfigPatching(it.alias))
            val tmp = Files.createTempFile("easydblab", "yaml")
            CommandYaml.mapper.writeValue(tmp.toFile(), yaml)

            // call the patch command on the server
            remoteOps.upload(it, tmp, remotePatch)
            tmp.deleteExisting()

            // Execute patch-config and handle errors. Its stdout and stderr print tagged with the host.
            // Check stdout for the success marker — stderr may contain sudo warnings (e.g. sudoers
            // parse warnings from third-party packages) that are harmless but non-empty.
            val patchResult = remoteOps.executeRemotely(it, "/usr/local/bin/patch-config $remotePatch")
            if (!patchResult.text.contains("Successfully patched")) {
                val reason = patchResult.stderr.ifEmpty { patchResult.text }.trim()
                eventBus.emit(Event.Cassandra.PatchFailed(it.alias, reason))
                error("patch-config failed on ${it.alias}: $reason")
            }

            // Create a temporary directory on the remote filesystem using mktemp
            val tempDir =
                remoteOps.executeRemotely(it, "mktemp -d -t easydblab.XXXXXX").text.trim()
            eventBus.emit(Event.Cassandra.TempDirCreated(tempDir, it.alias))

            // Upload files to the temporary directory first
            eventBus.emit(Event.Cassandra.ConfigFilesUploading(tempDir))
            remoteOps.uploadDirectory(it, context.workspaceFile(resolvedVersion.versionString), tempDir)

            // Make sure the destination directory exists
            remoteOps.executeRemotely(it, "sudo mkdir -p ${resolvedVersion.conf}").text

            // Copy files from temp directory to the final location
            eventBus.emit(Event.Cassandra.ConfigFilesCopying(it.alias, resolvedVersion.conf))
            remoteOps.executeRemotely(it, "sudo cp -R $tempDir/* ${resolvedVersion.conf}/").text

            // Change ownership of all files
            remoteOps
                .executeRemotely(
                    it,
                    "sudo chown -R cassandra:cassandra ${resolvedVersion.conf}",
                ).text

            // Clean up the temporary directory
            remoteOps.executeRemotely(it, "rm -rf $tempDir").text

            eventBus.emit(Event.Cassandra.ConfigUpdated(it.alias))
        }

        if (restart) {
            runNested(commandExecutor, Restart().apply { this.hosts = this@UpdateConfig.hosts })
        }
    }
}
