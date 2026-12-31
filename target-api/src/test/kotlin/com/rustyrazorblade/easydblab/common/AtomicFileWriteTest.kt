package com.rustyrazorblade.easydblab.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions

/**
 * The staged file of [writeTextAtomically] is readable by its owner only while it holds the new
 * text, so a secret (a kubeconfig token) never sits in a file another user can read, whatever the
 * target's own mode was. The JDK's own temporary-file default already gives this; the test
 * guards it against a change of how the staged file is made.
 */
class AtomicFileWriteTest {
    @TempDir
    lateinit var dir: File

    @ParameterizedTest(name = "target mode {0}")
    @ValueSource(strings = ["", "rw-r--r--", "rw-rw-rw-"])
    fun `the staged file is owner-only while it holds the text`(targetMode: String) {
        val target = File(dir, "kubeconfig")
        if (targetMode.isNotEmpty()) {
            target.writeText("old")
            Files.setPosixFilePermissions(target.toPath(), PosixFilePermissions.fromString(targetMode))
        }
        var stagedText = ""
        var stagedMode = emptySet<PosixFilePermission>()

        target.writeTextAtomically("secret") { staged ->
            stagedText = staged.readText()
            stagedMode = Files.getPosixFilePermissions(staged.toPath())
        }

        assertThat(stagedText).isEqualTo("secret")
        assertThat(PosixFilePermissions.toString(stagedMode)).isEqualTo("rw-------")
        assertThat(target.readText()).isEqualTo("secret")
        assertThat(dir.listFiles().orEmpty().map { it.name }).containsExactly("kubeconfig")
    }
}
