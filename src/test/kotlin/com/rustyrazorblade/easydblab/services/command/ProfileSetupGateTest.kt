package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.annotations.RequireProfileSetup
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.PicoCommand
import com.rustyrazorblade.easydblab.services.ProfileSetupCommandProvider
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.koin.test.get

/**
 * [ProfileSetupGate] runs setup through the lifecycle for a profile that is not set up, then says to
 * retry and exits 0; a failed setup ends the command with its code.
 */
class ProfileSetupGateTest : BaseKoinTest() {
    @RequireProfileSetup
    private class ProfileMarked

    private val setup = NoopCommand()
    private val ran = mutableListOf<PicoCommand>()
    private val annotations = ProfileMarked::class.annotations

    private fun gate() = ProfileSetupGate(context, get(), get(), ProfileSetupCommandProvider { setup }, get(), throwingExit)

    /** A call whose nested runner records the command and returns [exitCode]. */
    private fun recordingCall(exitCode: Int) =
        GateCall(NoopCommand(), annotations) { other ->
            ran += other
            exitCode
        }

    /** Controls: exit 1 instead of 0 (the code assertion fails); drop `RetryInstruction` (the event assertion fails). */
    @Test
    fun `a profile that is not set up runs setup, says to retry and exits 0`() {
        get<ProfileStore>().file.delete()
        val events = recordEvents(get<EventBus>())

        assertThatThrownBy { gate().check(recordingCall(0)) }
            .isInstanceOfSatisfying(ExitCalled::class.java) { assertThat(it.code).isZero() }

        assertThat(ran).containsExactly(setup)
        assertThat(events).contains(Event.Command.RetryInstruction)
    }

    /** Control: ignore the setup's code and go on to the retry line; the gate then exits. */
    @Test
    fun `a failed setup returns its exit code and neither retries nor exits`() {
        get<ProfileStore>().file.delete()
        val events = recordEvents(get<EventBus>())

        assertThat(gate().check(recordingCall(3))).isEqualTo(3)

        assertThat(events).doesNotContain(Event.Command.RetryInstruction)
    }

    /** Control: invert the `isSetup` test; setup runs for a set-up profile. */
    @Test
    fun `a set-up profile passes without running setup`() {
        assertThat(gate().check(recordingCall(0))).isNull()

        assertThat(ran).isEmpty()
    }

    @Test
    fun `applies is false without the annotation`() {
        assertThat(gate().applies(emptyList())).isFalse()
        assertThat(gate().applies(annotations)).isTrue()
    }
}
