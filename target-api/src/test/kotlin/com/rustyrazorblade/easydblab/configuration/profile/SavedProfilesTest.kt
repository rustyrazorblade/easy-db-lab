package com.rustyrazorblade.easydblab.configuration.profile

import com.rustyrazorblade.easydblab.common.Constants
import kotlinx.serialization.modules.EmptySerializersModule
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Guards which profile directories [SavedProfiles] lists: only set-up profiles with a valid name,
 * and listing makes nothing on disk.
 */
class SavedProfilesTest {
    @TempDir
    lateinit var root: File

    private val profilesDir: File get() = File(root, Constants.ConfigPaths.PROFILES_DIR)

    private fun saved() = SavedProfiles(profilesDir, EmptySerializersModule(), SetupBridgeDoubles.NoEarlierProfile)

    private fun setUp(name: String) {
        File(profilesDir, name).apply { mkdirs() }.resolve(Constants.ConfigPaths.PROFILE_FILE).writeText("{}")
    }

    /**
     * Control: drop the name filter, or the set-up filter, or the sort; a row of the list then
     * differs.
     */
    @Test
    fun `only set-up profiles with a valid name are listed, sorted`() {
        setUp("zeta")
        setUp("alpha")
        setUp("-bad")
        File(profilesDir, "empty").mkdirs()
        profilesDir.resolve("not-a-dir").writeText("x")

        assertThat(saved().names()).containsExactly("alpha", "zeta")
    }

    /** Control: `mkdirs` the profiles directory in the lister. */
    @Test
    fun `listing creates no directory`() {
        assertThat(saved().names()).isEmpty()

        assertThat(profilesDir).doesNotExist()
    }
}
