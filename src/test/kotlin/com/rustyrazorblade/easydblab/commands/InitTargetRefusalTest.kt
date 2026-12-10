package com.rustyrazorblade.easydblab.commands

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * `init` on a destination whose `init` is not built yet: the gate names the destination, so only the
 * missing `init` refuses it, before any option is checked or any file is written.
 */
class InitTargetRefusalTest : BaseKoinTest() {
    /** Control: move the check after `validateParameters()`; the `--db 0` error comes first. */
    @Test
    fun `init that is not available yet is refused before a bad option and changes nothing`() {
        val events = mutableListOf<Event>()
        getKoin().get<EventBus>().addListener(
            object : EventListener {
                override fun onEvent(envelope: EventEnvelope) {
                    events += envelope.event
                }

                override fun close() = Unit
            },
        )
        PreviewWorkspace.declare(getKoin(), PreviewWorkspace.fixPlugin(initAvailable = false), gate = "fix")
        val before = PreviewWorkspace.snapshot(context.workingDirectory)

        assertThatThrownBy { Init().apply { dbCount = 0 }.execute() }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("not available yet")

        assertThat(events).containsExactly(Event.Setup.InitNotAvailable("Fixture"))
        assertThat(Event.Setup.InitNotAvailable("Fixture").toDisplayString()).contains("not available yet")
        assertThat(PreviewWorkspace.snapshot(context.workingDirectory)).isEqualTo(before)
    }
}
