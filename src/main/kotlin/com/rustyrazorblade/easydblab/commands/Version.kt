package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.annotations.TargetLess
import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.kernel.PicoCommand
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import picocli.CommandLine.Command

/**
 * Displays the current version of easy-db-lab.
 */
@TargetLess
@Command(
    name = "version",
    description = ["Display the easy-db-lab version"],
)
class Version :
    PicoCommand,
    KoinComponent {
    private val context: Context by inject()

    override fun execute() {
        println(context.version.toString())
    }
}
