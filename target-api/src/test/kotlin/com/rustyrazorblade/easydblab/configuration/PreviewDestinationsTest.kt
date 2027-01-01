package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.RecordingEventListener
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import kotlinx.serialization.modules.EmptySerializersModule
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * The preview gate over a registry of one complete plugin (`done`) and two previews (`fix`, `next`).
 */
class PreviewDestinationsTest {
    private val recorder = RecordingEventListener()
    private val bus = EventBus().also { it.addListener(recorder) }

    private val plugins =
        TargetPlugins(
            listOf(
                FixtureTargetPlugin("done", EmptySerializersModule(), isVm = true),
                FixtureTargetPlugin("fix", EmptySerializersModule(), complete = false, isVm = true),
                FixtureTargetPlugin("next", EmptySerializersModule(), complete = false, isVm = true),
            ),
        )

    private fun enabledWith(gate: String?): List<String> = PreviewDestinations(environment(gate), plugins, bus).enabled().map { it.type }

    private fun environment(gate: String?): ProcessEnvironment =
        ProcessEnvironment(listOfNotNull(gate?.let { Constants.Environment.PREVIEW_DESTINATIONS to it }).toMap())

    @Test
    fun `with the gate unset only complete destinations are enabled`() {
        assertThat(enabledWith(null)).containsExactly("done")
    }

    /** Control: drop the named entries; `fix` is not enabled. */
    @Test
    fun `a named preview is enabled, in registry order`() {
        assertThat(enabledWith("fix")).containsExactly("done", "fix")
    }

    /** Control: treat `all` as a type name; it is rejected as unknown. */
    @Test
    fun `all enables every preview`() {
        assertThat(enabledWith(Constants.Environment.PREVIEW_DESTINATIONS_ALL)).containsExactly("done", "fix", "next")
    }

    @Test
    fun `entries are trimmed and empty entries are ignored`() {
        assertThat(enabledWith(" fix ,")).containsExactly("done", "fix")
        assertThat(enabledWith(",,")).containsExactly("done")
    }

    @ParameterizedTest
    @ValueSource(strings = ["gcp", "FIX", "all,gcp"])
    fun `an unknown entry fails, naming it and the known types`(gate: String) {
        val shown = gate.split(",").last()
        assertThatThrownBy { enabledWith(gate) }
            .isInstanceOf(CommandFailedException::class.java)
            .hasMessageContaining(Constants.Environment.PREVIEW_DESTINATIONS)
            .hasMessageContaining("'$shown'")
            .hasMessageContaining("done")
            .hasMessageContaining("fix")
            .hasMessageContaining("next")
        val refused = recorder.events.filterIsInstance<Event.Setup.UnknownPreviewDestination>().single()
        assertThat(refused.entries).containsExactly(shown)
        assertThat(refused.knownTypes).containsExactly("done", "fix", "next")
    }

    /** Control: drop the `distinct`; the event lists `gcp` twice. */
    @Test
    fun `an unknown entry given twice is named once`() {
        assertThatThrownBy { enabledWith("gcp,fix,gcp") }.isInstanceOf(CommandFailedException::class.java)
        val refused = recorder.events.filterIsInstance<Event.Setup.UnknownPreviewDestination>().single()
        assertThat(refused.entries).containsExactly("gcp")
    }

    /** Control: read the gate for a complete plugin too; the unknown entry fails it. */
    @Test
    fun `isEnabled never reads the gate for a complete plugin`() {
        val gate = PreviewDestinations(environment("gcp"), plugins, bus)

        assertThat(gate.isEnabled(plugins.forType("done"))).isTrue()
        assertThatThrownBy { gate.isEnabled(plugins.forType("fix")) }.isInstanceOf(CommandFailedException::class.java)
    }

    @Test
    fun `isEnabled answers for one plugin as enabled does`() {
        val gate = PreviewDestinations(environment("next"), plugins, bus)
        assertThat(gate.isEnabled(plugins.forType("next"))).isTrue()
        assertThat(gate.isEnabled(plugins.forType("fix"))).isFalse()
        assertThat(gate.isEnabled(plugins.forType("done"))).isTrue()
    }
}
