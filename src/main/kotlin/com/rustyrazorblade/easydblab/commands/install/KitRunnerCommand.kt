package com.rustyrazorblade.easydblab.commands.install

import com.rustyrazorblade.easydblab.annotations.RequiresProxy
import com.rustyrazorblade.easydblab.commands.PicoBaseCommand
import com.rustyrazorblade.easydblab.services.KitProcessEnvironment
import com.rustyrazorblade.easydblab.services.kit.KitDirectory
import com.rustyrazorblade.easydblab.services.kit.KitPhaseRequest
import com.rustyrazorblade.easydblab.services.kit.KitPhaseWorkflow
import org.koin.core.component.inject
import picocli.CommandLine
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Runs one phase of an installed kit (`easy-db-lab <kit> <phase>`): its typed steps, or else its
 * `bin/` script, with the cluster state variables in the environment. The work is
 * [KitPhaseWorkflow]'s; this command parses the options and returns its exit code.
 *
 * Shell steps, phase scripts and the hooks it fires run through [KitProcessEnvironment], so they get
 * the workspace tool wrappers and the absolute workspace kubeconfig. It is `@RequiresProxy`, so the
 * executor verifies or restarts the tunnel, and records its port, before the first step runs.
 */
@RequiresProxy
class KitRunnerCommand(
    private val kitName: String,
    private val kitDir: File,
    private val phaseName: String,
) : PicoBaseCommand() {
    @CommandLine.Option(
        names = ["--name"],
        description = ["Name passed to the phase script as BACKUP_NAME (default: timestamp)"],
    )
    var name: String = "backup-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}"

    val runtimeArgValues: MutableMap<String, String> = mutableMapOf()
    private val workflow: KitPhaseWorkflow by inject()

    private var processExitCode: Int = 0

    override fun execute() {
        processExitCode =
            workflow.run(
                KitPhaseRequest(
                    kit = KitDirectory(kitName, kitDir),
                    requestedPhase = phaseName,
                    stateSource = lazy { clusterState },
                    workspace = context.workingDirectory,
                    backupName = name,
                    runtimeArgs = runtimeArgValues.toMap(),
                ),
            )
    }

    override fun call(): Int {
        super.call()
        return processExitCode
    }
}
