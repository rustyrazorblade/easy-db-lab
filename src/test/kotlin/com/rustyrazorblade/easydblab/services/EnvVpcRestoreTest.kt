package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.configuration.ClusterState
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** [EnvVpcRestore] restores from the VPC that `EASY_DB_LAB_RESTORE_VPC` names, and builds nothing when it is unset. */
class EnvVpcRestoreTest {
    /** A restore service that records the VPCs it was asked for and answers with [answer]. */
    private class RecordingRestore(
        private val answer: Result<VpcRestoreResult>,
    ) : VpcRestoreService {
        val asked = mutableListOf<String>()

        override fun restoreFromVpc(vpcId: String): Result<VpcRestoreResult> {
            asked += vpcId
            return answer
        }
    }

    private fun environment(vararg pairs: Pair<String, String>) = ProcessEnvironment(mapOf(*pairs))

    /** Control: read `vpcRestoreService.value` before the variable; the service is then built. */
    @Test
    fun `with the variable unset nothing is restored and no restore service is built`() {
        val restore = lazy { RecordingRestore(Result.failure(IllegalStateException("unused"))) }

        EnvVpcRestore(environment(), restore).restoreIfRequested()

        assertThat(restore.isInitialized()).isFalse()
    }

    /** Control: ignore the variable and return; nothing is asked. */
    @Test
    fun `with it set the named VPC is restored`() {
        val restore = RecordingRestore(Result.success(VpcRestoreResult(ClusterState(name = "lab"), null)))

        EnvVpcRestore(environment("EASY_DB_LAB_RESTORE_VPC" to "vpc-0abc"), lazy { restore }).restoreIfRequested()

        assertThat(restore.asked).containsExactly("vpc-0abc")
    }

    /** Control: drop the rethrow; the failure is then only logged. */
    @Test
    fun `a failed restore propagates its failure`() {
        val failure = IllegalStateException("no such VPC")
        val restore = RecordingRestore(Result.failure(failure))

        assertThatThrownBy {
            EnvVpcRestore(environment("EASY_DB_LAB_RESTORE_VPC" to "vpc-0abc"), lazy { restore }).restoreIfRequested()
        }.isSameAs(failure)
    }
}
