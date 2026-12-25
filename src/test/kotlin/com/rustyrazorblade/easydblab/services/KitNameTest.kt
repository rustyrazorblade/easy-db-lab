package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.ReservedDatastore
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/**
 * The kit name rules. [listsExactly] matches a typed kit name against the workspace listing with
 * case, so the match does not depend on whether the file system folds case. [requireInstallableKitName]
 * refuses the reserved datastore names in any case, while the plain [requireKitName] rule (cleanup,
 * uninstall) still accepts them, and [KitRef.parse] treats only the exact lowercase names as reserved.
 */
class KitNameTest {
    private val listing = setOf("kafka", "clickhouse-bench", "profiles")

    @ParameterizedTest(name = "[{0}] listed: {1}")
    @CsvSource(
        "kafka, true",
        "clickhouse-bench, true",
        "KAFKA, false",
        "Kafka, false",
        "kafk, false",
        "kafka2, false",
        "CLICKHOUSE-BENCH, false",
    )
    fun `a name is listed only when it matches an entry exactly, case included`(
        name: String,
        listed: Boolean,
    ) {
        assertThat(listsExactly(listing, name)).isEqualTo(listed)
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["cassandra", "opensearch", "Cassandra", "OPENSEARCH"])
    fun installableRejectsReservedNames(name: String) {
        assertThatThrownBy { requireInstallableKitName(name) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("Invalid kit name '$name': reserved for the cluster's built-in datastore")
    }

    @Test
    fun plainRuleAcceptsReservedNames() {
        assertThat(requireKitName("cassandra")).isEqualTo("cassandra")
    }

    @Test
    fun kitRefParsesOnlyExactLowercaseAsReserved() {
        assertThat(KitRef.parse("cassandra")).isEqualTo(KitRef.Reserved(ReservedDatastore.CASSANDRA))
        assertThat(KitRef.parse("postgres")).isEqualTo(KitRef.Installed("postgres"))
        assertThatThrownBy { KitRef.parse("Cassandra") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("reserved for the cluster's built-in datastore")
    }
}
