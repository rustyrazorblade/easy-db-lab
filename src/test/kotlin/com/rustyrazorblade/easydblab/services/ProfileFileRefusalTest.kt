package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.AccountDefaultProfile
import com.rustyrazorblade.easydblab.common.ActiveProfile
import com.rustyrazorblade.easydblab.common.ProfileFileCheck
import com.rustyrazorblade.easydblab.common.ProfileSource
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * The shared refusal of an unreadable `default-profile`, which the workspace check and the VPC
 * restore both run: it refuses only when that file decided the active profile.
 *
 * Strategy: the two sides of the source rule over one broken file; [ProfileFileCheckTest] holds the
 * table over every source.
 */
class ProfileFileRefusalTest {
    @TempDir
    lateinit var userDir: File

    private val emitted = mutableListOf<Event>()

    private val eventBus =
        EventBus().also {
            it.addListener(
                object : EventListener {
                    override fun onEvent(envelope: EventEnvelope) {
                        emitted.add(envelope.event)
                    }

                    override fun close() = Unit
                },
            )
        }

    private fun refuse(active: ActiveProfile) {
        AccountDefaultProfile(userDir).file.writeText("../x\n")
        eventBus.refuseUnreadableAccountDefault(ProfileFileCheck(userDir), active)
    }

    @Test
    fun `an unreadable default-profile that decided the profile refuses, naming the file`() {
        assertThatThrownBy { refuse(ActiveProfile.BUILT_IN) }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining(AccountDefaultProfile(userDir).file.absolutePath)
        assertThat(emitted.filterIsInstance<Event.Setup.ProfileFileUnreadable>().map { it.source })
            .containsExactly(ProfileSource.ACCOUNT_DEFAULT)
    }

    /** Control: drop the source filter in [ProfileFileCheck.problem]; this case refuses. */
    @Test
    fun `an unreadable default-profile passes when EASY_DB_LAB_PROFILE decided the profile`() {
        assertThatCode { refuse(ActiveProfile("lab", ProfileSource.ENVIRONMENT)) }.doesNotThrowAnyException()
        assertThat(emitted).isEmpty()
    }
}
