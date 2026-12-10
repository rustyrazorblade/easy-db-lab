package com.rustyrazorblade.easydblab.output

import com.rustyrazorblade.easydblab.TestPrompter
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** The shared setup prompts over a scripted prompter and an event bus that records what it emits. */
class SetupPromptsTest {
    private val events = mutableListOf<Event>()
    private val bus = EventBus().also { it.addListener(Recorder(events)) }

    private class Recorder(
        private val events: MutableList<Event>,
    ) : EventListener {
        override fun onEvent(envelope: EventEnvelope) {
            events += envelope.event
        }

        override fun close() = Unit
    }

    private fun prompts(prompter: TestPrompter) = SetupPrompts(prompter, bus)

    private fun digit(answer: String): SetupPrompts.Answer<Int> =
        answer.toIntOrNull()?.let { SetupPrompts.Answer.Accepted(it) } ?: SetupPrompts.Answer.Rejected("not a number")

    @Test
    fun `askUntilValid returns the first accepted answer and reports each rejected one`() {
        val prompter = TestPrompter().also { it.addSequentialResponses("count", "x", "7") }

        val value = prompts(prompter).askUntilValid("count?", "1", check = ::digit)

        assertThat(value).isEqualTo(7)
        assertThat(events).containsExactly(Event.Setup.AnswerNotAccepted("count?", "x", "not a number", 1, 3))
    }

    /** Control: remove the try limit; the fourth answer is accepted and no exception is thrown. */
    @Test
    fun `askUntilValid fails after the last attempt and reads no further answer`() {
        val prompter = TestPrompter().also { it.addSequentialResponses("count", "a", "b", "c", "4") }

        assertThatThrownBy { prompts(prompter).askUntilValid("count?", "1", check = ::digit) }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining("'c'")

        assertThat(prompter.getCallLog()).hasSize(3)
        assertThat(events.last()).isEqualTo(Event.Setup.PromptAttemptsExhausted("count?", "c", 3))
    }

    @Test
    fun `askUntilValid refuses a non-positive attempt count`() {
        assertThatThrownBy { prompts(TestPrompter()).askUntilValid("count?", "1", attempts = 0, check = ::digit) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `promptIfMissing keeps a saved value, skips a skippable blank and asks otherwise`() {
        val prompter = TestPrompter(mapOf("Org" to "asked"))
        val prompts = prompts(prompter)

        assertThat(prompts.promptIfMissing("saved", PromptField("Org?", ""))).isEqualTo("saved")
        assertThat(prompts.promptIfMissing(null, PromptField("Org?", "", skippable = true))).isEmpty()
        assertThat(prompter.getCallLog()).isEmpty()
        assertThat(prompts.promptIfMissing(null, PromptField("Org?", "", secret = true))).isEqualTo("asked")
        assertThat(prompter.getCallLog().single().secret).isTrue()
    }

    @Test
    fun `promptForUpdate shows the current value masked and keeps it on a blank answer`() {
        val prompter = TestPrompter(mapOf("Key" to ""))

        val kept = prompts(prompter).promptForUpdate("Key", "secret123", secret = true)

        assertThat(kept).isEqualTo("secret123")
        assertThat(prompter.getCallLog().single().question).isEqualTo("Key? [s****]")
    }

    @Test
    fun `maskValue shows the first character, or not set`() {
        assertThat(SetupPrompts.maskValue("abc")).isEqualTo("a****")
        assertThat(SetupPrompts.maskValue("")).isEqualTo("(not set)")
    }

    @Test
    fun `email reuses a saved address and shows the tags note either way`() {
        val prompter = TestPrompter(mapOf("email" to "new@example.com"))
        val prompts = prompts(prompter)

        assertThat(prompts.email("saved@example.com")).isEqualTo("saved@example.com")
        assertThat(prompts.email(null)).isEqualTo("new@example.com")
        assertThat(events).containsExactly(Event.Setup.EmailPromptInfo, Event.Setup.EmailPromptInfo)
    }
}
