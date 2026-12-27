package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.ActiveProfile
import com.rustyrazorblade.easydblab.common.ProfileSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * Guards the one-request rule of [ProfileRestartRequest]: the CLI runs at most once more, so a
 * second request in one graph is a defect that must fail loudly and keep the first request.
 *
 * Strategy: one example, the only case the rule has; a first request is covered by the setup tests.
 */
class ProfileRestartRequestTest {
    /** Control: drop the `check`; the second request replaces the first and nothing throws. */
    @Test
    fun `a second request in one graph fails and keeps the first`() {
        val restart = ProfileRestartRequest()
        val first = ActiveProfile("lab", ProfileSource.COMMAND_OPTION)
        restart.request(first)

        assertThatThrownBy { restart.request(ActiveProfile("other", ProfileSource.COMMAND_OPTION)) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("'lab' was already requested")
        assertThat(restart.requested).isEqualTo(first)
    }
}
