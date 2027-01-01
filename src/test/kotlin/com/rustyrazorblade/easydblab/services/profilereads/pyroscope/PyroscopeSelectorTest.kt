package com.rustyrazorblade.easydblab.services.profilereads.pyroscope

import com.rustyrazorblade.easydblab.services.ProfileCriteria
import com.rustyrazorblade.easydblab.services.PromMatcher
import com.rustyrazorblade.easydblab.services.PromQl
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

/** The label selector [PyroscopeSelector] renders for each filter, and that a native selector passes as typed. */
class PyroscopeSelectorTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("filters")
    fun `a filter renders cluster first, then service, host and sorted labels`(
        filter: ProfileCriteria.Filter,
        expected: String,
    ) {
        assertThat(PyroscopeSelector.render(filter)).isEqualTo(expected)
        assertThat(PyroscopeSelector.of(filter)).isEqualTo(expected)
    }

    @Test
    fun `extra matchers follow the filter's own, and an alternation keeps a dot literal`() {
        val alternation = PromMatcher.re("service_name", PromQl.regexAlternation(listOf("default/x.y", "a+b")))

        val rendered = PyroscopeSelector.render(ProfileCriteria.Filter(cluster = "lab-1", host = "db1"), listOf(alternation))

        assertThat(rendered).isEqualTo("""{cluster="lab-1", hostname="db1", service_name=~"default/x\\.y|a\\+b"}""")
    }

    @Test
    fun `a native selector is sent exactly as typed, with no cluster scope`() {
        val typed = """{service_name="cassandra",cluster=~".*"}"""

        assertThat(PyroscopeSelector.of(ProfileCriteria.Native(typed))).isEqualTo(typed)
    }

    companion object {
        @JvmStatic
        fun filters(): List<Arguments> =
            listOf(
                Arguments.of(ProfileCriteria.Filter(cluster = "lab-1"), """{cluster="lab-1"}"""),
                Arguments.of(
                    ProfileCriteria.Filter(cluster = "lab-1", service = "cassandra"),
                    """{cluster="lab-1", service_name="cassandra"}""",
                ),
                Arguments.of(ProfileCriteria.Filter(cluster = "lab-1", host = "db1"), """{cluster="lab-1", hostname="db1"}"""),
                Arguments.of(
                    ProfileCriteria.Filter(
                        cluster = "lab-1",
                        service = "cassandra",
                        host = "db1",
                        labels = mapOf("zone" to "a", "profiler" to "asprof"),
                    ),
                    """{cluster="lab-1", service_name="cassandra", hostname="db1", profiler="asprof", zone="a"}""",
                ),
                Arguments.of(
                    ProfileCriteria.Filter(cluster = "lab-1", service = """say "hi" \ bye"""),
                    """{cluster="lab-1", service_name="say \"hi\" \\ bye"}""",
                ),
            )
    }
}
