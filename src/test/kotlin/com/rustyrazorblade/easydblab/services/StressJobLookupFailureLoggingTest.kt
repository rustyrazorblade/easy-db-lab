package com.rustyrazorblade.easydblab.services

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.IOException

/**
 * [startsNewLookupFailure]: which failed job lookups in the stress wait log a stack trace. The wait
 * keeps the last failure and clears it on a successful look, so a sequence of looks is replayed here the
 * same way, counting the looks that would log a trace.
 */
class StressJobLookupFailureLoggingTest {
    /** Each look is a failure, or null for a successful look; returns the indexes that log a trace. */
    private fun tracedLooks(looks: List<Throwable?>): List<Int> {
        var previous: Throwable? = null
        return looks.withIndex().mapNotNull { (index, failure) ->
            val traced = failure != null && startsNewLookupFailure(previous, failure)
            previous = failure
            index.takeIf { traced }
        }
    }

    @Test
    fun `three identical failures in a row log one trace`() {
        val looks = List(3) { IOException("connection refused") }

        assertThat(tracedLooks(looks)).containsExactly(0)
    }

    @Test
    fun `a change of failure class logs a new trace`() {
        val looks =
            listOf(IOException("refused"), IOException("refused"), IllegalStateException("bad answer"), IllegalStateException("bad"))

        assertThat(tracedLooks(looks)).containsExactly(0, 2)
    }

    @Test
    fun `a failure after a successful look logs a new trace`() {
        val looks = listOf(IOException("refused"), null, IOException("refused"))

        assertThat(tracedLooks(looks)).containsExactly(0, 2)
    }
}
