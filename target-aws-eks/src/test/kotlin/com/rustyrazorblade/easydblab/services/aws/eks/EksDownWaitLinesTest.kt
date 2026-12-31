package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.events.eks.Eks
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.io.File

/**
 * `down` prints each wait once: in every `down` scenario, no wait line repeats. A wait that ran
 * twice from the same start, such as a second settle of a cluster that is already active or gone,
 * prints the same line twice, since the poll clock moves only when a wait sleeps.
 */
class EksDownWaitLinesTest {
    @TempDir
    lateinit var dir: File

    companion object {
        @JvmStatic
        fun downScenarios(): List<EksScenario> = EksScenarios.ALL.filter { it.command == EksCommand.DOWN }
    }

    @ParameterizedTest
    @MethodSource("downScenarios")
    fun `down prints no wait line twice`(scenario: EksScenario) {
        val rig = EksRig(dir).also(scenario.arrange)

        rig.down()

        val lines = rig.events.filterIsInstance<Eks.WaitProgress>().map { it.toDisplayString() }
        assertThat(lines).isNotEmpty().doesNotHaveDuplicates()
    }
}
