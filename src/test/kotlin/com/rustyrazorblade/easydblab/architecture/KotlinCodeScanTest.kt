package com.rustyrazorblade.easydblab.architecture

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The comment stripper the source-scan rules read through: what it keeps decides whether a rule
 * sees a literal, so each case is one a heuristic got wrong.
 */
class KotlinCodeScanTest {
    private fun code(vararg lines: String): List<String> = KotlinCodeScan.codeLines(lines.toList()).map { it.value }

    @Test
    fun `a trailing line comment is dropped and the code before it is kept`() {
        assertThat(code("val a = path() // s3://x")).containsExactly("val a = path()")
    }

    @Test
    fun `comment markers inside a string are string text`() {
        assertThat(code("val glob = \"/*\"", "val next = 1")).containsExactly("val glob = \"/*\"", "val next = 1")
        assertThat(code("val url = \"http://host\" // note")).containsExactly("val url = \"http://host\"")
    }

    @Test
    fun `a quote in a char literal opens no string`() {
        assertThat(code("if (c == '\"') glob = \"/*\"", "val u = \"s3://x\""))
            .containsExactly("if (c == '\"') glob = \"/*\"", "val u = \"s3://x\"")
        assertThat(code("val q = '\\'' // c")).containsExactly("val q = '\\''")
    }

    @Test
    fun `a string nested in a template expression is a string, and the outer string resumes after it`() {
        assertThat(code("val u = \"${'$'}{p ?: \"s3://x\"}\" // c")).containsExactly("val u = \"${'$'}{p ?: \"s3://x\"}\"")
        assertThat(code("val v = \"${'$'}{m.map { \"a\" }}//b\" // c")).containsExactly("val v = \"${'$'}{m.map { \"a\" }}//b\"")
        assertThat(code("val s = \"\"\"", "  ${'$'}{f(\"//x\")} // kept", "\"\"\"", "// after"))
            .containsExactly("val s = \"\"\"", "${'$'}{f(\"//x\")} // kept", "\"\"\"")
    }

    @Test
    fun `an escaped quote does not end a string`() {
        assertThat(code("val q = \"a\\\"//b\" // c")).containsExactly("val q = \"a\\\"//b\"")
    }

    @Test
    fun `every line of a raw string is code, including ones that look like comments`() {
        assertThat(code("val s = \"\"\"", "  // inside", "  /* inside */", "\"\"\"", "// after"))
            .containsExactly("val s = \"\"\"", "// inside", "/* inside */", "\"\"\"")
    }

    @Test
    fun `an apostrophe or a comment marker in a backtick name opens nothing`() {
        assertThat(code("fun `the test's a/* glob`() = \"s3://b\" // c", "val a = 1"))
            .containsExactly("fun `the test's a/* glob`() = \"s3://b\"", "val a = 1")
    }

    @Test
    fun `a block comment spans lines and the code after its end is kept`() {
        assertThat(code("/**", " * doc", " */ val a = 1", "/* x */ val b = \"\"\"", "  // raw", "\"\"\""))
            .containsExactly("val a = 1", "val b = \"\"\"", "// raw", "\"\"\"")
    }
}
