package com.rustyrazorblade.easydblab.services.kit

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * How [KitDirectory.script] finds a phase's `bin/` script: `<phase>.sh` first, else a bare
 * `<phase>` only when it is executable, so a data file that shares a phase's name is never run.
 */
class KitDirectoryTest {
    @TempDir
    lateinit var dir: File

    private fun binFile(name: String): File = File(dir, "bin/$name").also { it.parentFile.mkdirs() }.apply { writeText("#!/bin/sh\n") }

    @Test
    fun `aBareExecutableIsThePhaseScript`() {
        val bare = binFile("backup")
        assertThat(bare.setExecutable(true)).isTrue()

        assertThat(KitDirectory("mydb", dir).script("backup")).isEqualTo(bare)
    }

    @Test
    fun `aBareFileThatIsNotExecutableIsNoScript`() {
        val bare = binFile("backup")
        assertThat(bare.setExecutable(false)).isTrue()

        assertThat(KitDirectory("mydb", dir).script("backup")).isNull()
    }

    @Test
    fun `aShellScriptWinsOverABareExecutable`() {
        val withSuffix = binFile("backup.sh")
        assertThat(binFile("backup").setExecutable(true)).isTrue()

        assertThat(KitDirectory("mydb", dir).script("backup")).isEqualTo(withSuffix)
    }
}
