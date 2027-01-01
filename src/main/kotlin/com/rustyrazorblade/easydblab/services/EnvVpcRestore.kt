package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import io.github.oshai.kotlinlogging.KotlinLogging

/**
 * Restores the workspace from the VPC that `EASY_DB_LAB_RESTORE_VPC` names, before a top-level
 * command that is not target-less. This recovers the state of an existing environment without a
 * command-line flag.
 *
 * It reads the variable first, and builds the restore service only when the variable is set. With
 * it unset no EC2 or S3 client is built, so a first-run `init` or `up` still reaches the profile
 * setup gate with no `profile.yaml`.
 */
class EnvVpcRestore(
    private val environment: ProcessEnvironment,
    private val vpcRestoreService: Lazy<VpcRestoreService>,
) {
    /** Restores from the VPC the variable names; does nothing when it is unset. A failed restore throws. */
    fun restoreIfRequested() {
        val vpcId = environment[Constants.Environment.RESTORE_VPC] ?: return

        vpcRestoreService.value
            .restoreFromVpc(vpcId)
            .onFailure { error ->
                log.error(error) { "Failed to restore from VPC: $vpcId" }
                throw error
            }
    }

    companion object {
        private val log = KotlinLogging.logger {}
    }
}
