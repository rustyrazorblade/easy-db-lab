package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.annotations.BindsWorkspace
import com.rustyrazorblade.easydblab.common.StoredProfileName
import com.rustyrazorblade.easydblab.common.WorkspaceLocalStateFile
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.koin.test.get

/** [WorkspaceBindGate] binds an unbound workspace to the active profile for a [BindsWorkspace] command. */
class WorkspaceBindGateTest : BaseKoinTest() {
    @BindsWorkspace
    private class BindingMarked

    /** Control: skip `bind`; `state.local.json` stays absent. */
    @Test
    fun `a BindsWorkspace command binds an unbound workspace to the active profile`() {
        val gate = WorkspaceBindGate(context, get())
        val annotations = BindingMarked::class.annotations

        assertThat(gate.applies(annotations)).isTrue()
        assertThat(gate.check(callFor(annotations))).isNull()

        assertThat(WorkspaceLocalStateFile(context.workingDirectory).read())
            .isEqualTo(StoredProfileName.Found(context.activeProfile.name))
    }

    @Test
    fun `applies is false without the annotation`() {
        assertThat(WorkspaceBindGate(context, get()).applies(emptyList())).isFalse()
    }
}
