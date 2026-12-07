package com.rustyrazorblade.easydblab.configuration

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Where kit scripts find the easy-db-lab launcher: the fixed install path, else the app home's bin. */
class EasyDbLabExecTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun resolvesTheFixedPathWhenTheFileExists() {
        val fixed = File(tempDir, "easy-db-lab")
        fixed.createNewFile()

        assertThat(TemplateVariables.resolveEasyDbLabExec(fixed)).isEqualTo(fixed.absolutePath)
    }

    @Test
    fun fallsBackToTheAppHomeWhenTheFixedPathDoesNotExist() {
        val missing = File(tempDir, "nonexistent-easy-db-lab")
        System.setProperty("easydblab.apphome", "/opt/easy-db-lab")

        try {
            val result = TemplateVariables.resolveEasyDbLabExec(missing)
            assertThat(result).isEqualTo("/opt/easy-db-lab/bin/easy-db-lab")
        } finally {
            System.clearProperty("easydblab.apphome")
        }
    }
}
