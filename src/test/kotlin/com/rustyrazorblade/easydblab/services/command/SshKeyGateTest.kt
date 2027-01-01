package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.annotations.RequireSSHKey
import com.rustyrazorblade.easydblab.configuration.profile.ProfileStore
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.koin.test.get
import java.io.File

/** [SshKeyGate] ends the process with exit code 1 when the profile's SSH key file is missing. */
class SshKeyGateTest : BaseKoinTest() {
    @RequireSSHKey
    private class KeyMarked

    private val annotations = KeyMarked::class.annotations

    private fun gate() = SshKeyGate(get(), get(), throwingExit)

    /** Control: check another path; the event then names the wrong file. */
    @Test
    fun `a missing key emits SshKeyMissing with the key path and exits 1`() {
        val keyPath = get<ProfileStore>().sshKeyPath
        File(keyPath).delete()
        val events = recordEvents(get<EventBus>())

        assertThatThrownBy { gate().check(callFor(annotations)) }
            .isInstanceOfSatisfying(ExitCalled::class.java) { assertThat(it.code).isEqualTo(1) }

        assertThat(events).containsExactly(Event.Command.SshKeyMissing(keyPath))
    }

    /** Control: invert the `exists` test; the gate then exits. */
    @Test
    fun `a present key passes`() {
        File(get<ProfileStore>().sshKeyPath).apply { parentFile.mkdirs() }.writeText("key")

        assertThat(gate().check(callFor(annotations))).isNull()
    }

    @Test
    fun `applies is false without the annotation`() {
        assertThat(gate().applies(emptyList())).isFalse()
        assertThat(gate().applies(annotations)).isTrue()
    }
}
