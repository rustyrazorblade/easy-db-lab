package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.BaseKoinTest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.koin.test.get

/**
 * Every [BaseKoinTest] graph binds a [ProcessExit] that throws [ExitCalled], so no test reaches the
 * real `exitProcess` and kills the Gradle worker. Control: bind the real exit in `TestModules`; the
 * worker then exits here instead of failing.
 */
class ProcessExitGuardTest : BaseKoinTest() {
    @Test
    fun `the test graph's ProcessExit throws ExitCalled`() {
        assertThatThrownBy { get<ProcessExit>().exit(7) }
            .isInstanceOfSatisfying(ExitCalled::class.java) { assertThat(it.code).isEqualTo(7) }
    }
}
