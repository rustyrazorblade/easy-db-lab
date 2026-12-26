package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * [CassandraDataLayout] is the list `cleanup --kit cassandra` remakes. `setup_instance.sh` cannot
 * read it, so this test holds the two together: the directories the script makes under Cassandra's
 * data directory, with their final owner and mode, are exactly the list plus the data directory.
 */
class CassandraDataLayoutTest {
    @Test
    fun layoutIsWhatSetupInstanceMakes() {
        val fromLayout =
            mapOf("" to DirectoryPermissions(Constants.Cassandra.DATA_DIR_OWNER, Constants.Cassandra.DATA_DIR_MODE)) +
                CassandraDataLayout.subdirectories.associate { it.path to DirectoryPermissions(it.owner, it.mode) }

        assertThat(DirectoryModel.setupInstanceTree()).isEqualTo(fromLayout)
    }

    /** The model reads the script's owner and mode rules, so a match above is not two empty maps. */
    @Test
    fun setupInstanceTreeHoldsTheOwnersAndModesThatDiffer() {
        val tree = DirectoryModel.setupInstanceTree()

        assertThat(tree["stress"]).isEqualTo(DirectoryPermissions("ubuntu:ubuntu", "755"))
        assertThat(tree["artifacts"]).isEqualTo(DirectoryPermissions("cassandra:cassandra", "777"))
        assertThat(tree["tmp"]).isEqualTo(DirectoryPermissions("root:root", "777"))
        assertThat(tree["logs/sidecar"]).isEqualTo(DirectoryPermissions("cassandra:cassandra", "755"))
    }
}
