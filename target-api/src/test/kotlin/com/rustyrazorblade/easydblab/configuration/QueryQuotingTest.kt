package com.rustyrazorblade.easydblab.configuration

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class QueryQuotingTest {
    @Test
    fun `a plain value is wrapped in double quotes`() {
        assertThat(quoteLabelValue("db0")).isEqualTo("\"db0\"")
    }

    @Test
    fun `quotes and backslashes are escaped, so the value cannot end the string early`() {
        assertThat(quoteLabelValue("""a"b\c""")).isEqualTo("""a\"b\\c""".let { "\"" + it + "\"" })
    }

    @Test
    fun `a backslash before a quote is escaped once each, not merged`() {
        // The value is  \"  : the backslash becomes two, then the quote gets its own.
        assertThat(quoteLabelValue("\\\"")).isEqualTo("\"" + "\\\\" + "\\\"" + "\"")
    }
}
