package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.NodeOutput
import com.rustyrazorblade.easydblab.output.NodeOutputTail
import com.rustyrazorblade.easydblab.output.OutputHandler
import com.rustyrazorblade.easydblab.output.RecordingNodeOutput
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.koin.test.get

/**
 * The neutral test base and modules every module's tests share: an emitted event must land in the
 * captured output on the side its kind says, and the node output bindings must be one recorder.
 */
class NeutralTestModulesTest : NeutralKoinTest() {
    @Test
    fun anEmittedEventLandsInTheCapturedOutputAsAMessageOrAnError() {
        val bus = get<EventBus>()

        bus.emit(Event.Message("hello"))
        bus.emit(Event.Error("broke", detail = "why"))

        val output = get<OutputHandler>() as BufferedOutputHandler
        assertThat(output.messages).containsExactly("hello")
        assertThat(output.errors.map { it.first }).containsExactly("broke\nwhy")
    }

    @Test
    fun theNodeOutputBindingsAreOneRecorder() {
        val recorder = get<RecordingNodeOutput>()

        assertThat(get<NodeOutput>()).isSameAs(recorder)
        assertThat(get<NodeOutputTail>()).isSameAs(recorder)
    }
}
