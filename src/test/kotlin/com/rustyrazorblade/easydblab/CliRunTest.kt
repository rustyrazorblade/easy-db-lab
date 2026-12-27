package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.common.ActiveProfile
import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.common.ProfileSource
import com.rustyrazorblade.easydblab.common.StartupProfile
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Guards how many times [CliRun.run] runs the CLI and over which profile.
 *
 * Strategy: `once` is a recording function that returns a scripted request per call, so each case
 * is the sequence of requests and the runs it must produce. The whole run over a real graph is
 * `SetupProfileNameIntegrationTest`.
 */
class CliRunTest {
    private val ready =
        StartupProfile.Ready(
            File("/work"),
            File("/user"),
            ProcessEnvironment(mapOf("A" to "1")),
            ActiveProfile.BUILT_IN,
        )

    private val lab = ActiveProfile("lab", ProfileSource.COMMAND_OPTION)

    private val runs = mutableListOf<StartupProfile.Ready>()

    private fun recording(vararg requests: ActiveProfile?): (StartupProfile.Ready) -> ActiveProfile? =
        { run ->
            runs.add(run)
            requests.getOrNull(runs.size - 1)
        }

    /** Control: run again whatever the first run returned; a second call is made. */
    @Test
    fun `no request runs the CLI once`() {
        CliRun.run(ready, recording(null))

        assertThat(runs).containsExactly(ready)
    }

    /** Control: pass `ready` unchanged to the second run; its profile is the startup one. */
    @Test
    fun `a request runs the CLI once more over the requested profile, with the same directories and environment`() {
        CliRun.run(ready, recording(lab, null))

        assertThat(runs).containsExactly(ready, ready.copy(profile = lab))
    }

    /** Control: loop while a run returns a request; a third call is made and nothing throws. */
    @Test
    fun `a request from the second run is a defect and runs nothing more`() {
        assertThatThrownBy { CliRun.run(ready, recording(lab, lab, null)) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("defect")
        assertThat(runs).hasSize(2)
    }
}
