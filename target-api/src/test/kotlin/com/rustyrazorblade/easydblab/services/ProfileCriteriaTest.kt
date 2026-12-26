package com.rustyrazorblade.easydblab.services

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * A [ProfileCriteria.Filter] holds only Prometheus label names in its labels, because a selector
 * writes a name as it is: a name that could close the selector or add a matcher is refused when
 * the filter is built.
 */
class ProfileCriteriaTest {
    @ParameterizedTest
    @ValueSource(strings = ["env", "_private", "Zone_2", "a", "__name__"])
    fun `a label name is accepted`(name: String) {
        assertThat(ProfileCriteria.Filter("lab", labels = mapOf(name to "v")).labels).containsKey(name)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "2env", "env-x", "env.x", "a b", "x=\"y\"", "x\"}", "a,cluster", "é", "x\n"])
    fun `a name that is not a label name is refused and named`(name: String) {
        assertThatThrownBy { ProfileCriteria.Filter("lab", labels = mapOf(name to "v")) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("'$name' is not a valid label name")
    }
}
