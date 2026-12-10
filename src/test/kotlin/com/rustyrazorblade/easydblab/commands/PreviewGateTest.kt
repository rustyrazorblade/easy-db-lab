package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.RecordingEventListener
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * `init` on a profile whose destination is the preview `fix`: the gate refuses it unless the gate
 * names it, before `init` reads its options or writes a file. A refused `init` leaves the workspace
 * as it was. Each case that passes the gate gives `--db 0`, so the option check is the first thing
 * after the gate, and its error shows that the gate let `init` through.
 */
class PreviewGateTest : BaseKoinTest() {
    private val recorder = RecordingEventListener()
    private val events: List<Event> get() = recorder.events

    @BeforeEach
    fun recordEvents() {
        getKoin().get<EventBus>().addListener(recorder)
    }

    private fun initWithNoDatabases() = Init().apply { dbCount = 0 }

    /** Control: move the gate after `extractResourceFiles()`; the workspace gains files. */
    @Test
    fun `init on a preview the gate does not name fails and leaves the workspace unchanged`() {
        PreviewWorkspace.declare(getKoin(), PreviewWorkspace.fixPlugin(), gate = null)
        val before = PreviewWorkspace.snapshot(context.workingDirectory)

        assertThatThrownBy { Init().execute() }.isInstanceOf(CommandFailedException::class.java)

        assertThat(events).contains(Event.Setup.DestinationNotEnabled("Fixture", "fix", Constants.Environment.PREVIEW_DESTINATIONS))
        assertThat(PreviewWorkspace.snapshot(context.workingDirectory)).isEqualTo(before)
    }

    /** Control: drop the named entries; `fix` is refused by the gate. */
    @ParameterizedTest
    @ValueSource(strings = ["fix", "all", " fix ,"])
    fun `init on a preview the gate names passes the gate`(gate: String) {
        PreviewWorkspace.declare(getKoin(), PreviewWorkspace.fixPlugin(), gate)

        assertThatThrownBy { initWithNoDatabases().execute() }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("Number of database instances must be positive")

        assertThat(events.filterIsInstance<Event.Setup.DestinationNotEnabled>()).isEmpty()
    }

    @Test
    fun `init on a complete destination passes the gate with it unset`() {
        PreviewWorkspace.declare(getKoin(), PreviewWorkspace.fixPlugin(complete = true), gate = null)

        assertThatThrownBy { initWithNoDatabases().execute() }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("Number of database instances must be positive")
    }

    @Test
    fun `an unknown gate entry fails init, naming it`() {
        PreviewWorkspace.declare(getKoin(), PreviewWorkspace.fixPlugin(), gate = "gcp")
        val before = PreviewWorkspace.snapshot(context.workingDirectory)

        assertThatThrownBy { initWithNoDatabases().execute() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("'gcp'")
            .hasMessageContaining(Constants.Environment.PREVIEW_DESTINATIONS)

        assertThat(events.filterIsInstance<Event.Setup.UnknownPreviewDestination>().single().entries).containsExactly("gcp")

        assertThat(PreviewWorkspace.snapshot(context.workingDirectory)).isEqualTo(before)
    }

    /** Control: return true for a complete plugin before the gate is read; `init` passes the gate. */
    @Test
    fun `an unknown gate entry fails init on a complete destination too`() {
        PreviewWorkspace.declare(getKoin(), PreviewWorkspace.fixPlugin(complete = true), gate = "gcp")
        val before = PreviewWorkspace.snapshot(context.workingDirectory)

        assertThatThrownBy { initWithNoDatabases().execute() }.isInstanceOf(CommandFailedException::class.java)

        assertThat(events.filterIsInstance<Event.Setup.UnknownPreviewDestination>().single().entries).containsExactly("gcp")
        assertThat(PreviewWorkspace.snapshot(context.workingDirectory)).isEqualTo(before)
    }
}
