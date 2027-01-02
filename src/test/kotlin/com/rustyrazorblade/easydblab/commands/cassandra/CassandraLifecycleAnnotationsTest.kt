package com.rustyrazorblade.easydblab.commands.cassandra

import com.rustyrazorblade.easydblab.annotations.RequireSSHKey
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * `cassandra start`, `restart` and `stop` all reach the db nodes over SSH, so each requires the
 * SSH key. The executor's check ends the process when the key is missing, so the annotation is
 * the seam a unit test can read.
 */
class CassandraLifecycleAnnotationsTest {
    @Test
    fun `startRestartAndStopRequireAnSshKey`() {
        val commands = listOf(Start::class.java, Restart::class.java, Stop::class.java)

        assertThat(commands.filter { it.getAnnotation(RequireSSHKey::class.java) == null }).isEmpty()
    }
}
