package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.annotations.TargetLess
import com.rustyrazorblade.easydblab.common.ProfileFileCheck
import com.rustyrazorblade.easydblab.common.WorkspaceLocalStateFile
import com.rustyrazorblade.easydblab.configuration.profile.ProfileAccess
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.services.WorkspaceTargetCheck
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.koin.test.get

/** [WorkspaceTargetGate] runs the real workspace check for every command that is not target-less. */
class WorkspaceTargetGateTest : BaseKoinTest() {
    @TargetLess
    private class TargetLessMarked

    private fun gate(): WorkspaceTargetGate {
        val store = get<ProfileStore>()
        return WorkspaceTargetGate(
            WorkspaceTargetCheck(
                get(),
                store,
                ProfileAccess(store::load),
                get(),
                ProfileFileCheck(context.easyDbLabUserDirectory),
                get(),
            ) { context.activeProfile },
        )
    }

    /** Control: make `check` return null without calling `verify`; nothing is refused. */
    @Test
    fun `a targeted command is refused by a workspace bound to another profile`() {
        WorkspaceLocalStateFile(context.workingDirectory).bind("another")
        val gate = gate()

        assertThat(gate.applies(emptyList())).isTrue()
        assertThatThrownBy { gate.check(callFor(emptyList())) }.isInstanceOf(CommandFailedException::class.java)
    }

    /** Control: drop the `isTargetLess` test from `applies`; it is then true. */
    @Test
    fun `applies is false for a target-less command`() {
        assertThat(gate().applies(TargetLessMarked::class.annotations)).isFalse()
    }
}
