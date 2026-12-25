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
    private companion object {
        const val DNS_RULE =
            "a kit instance name names Kubernetes objects and a Helm release, so use lowercase letters, digits and '-', " +
                "start with a letter, end with a letter or digit, and keep it to 53 characters"
    }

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

    /**
     * An installed kit names K8s objects and a Helm release, so its name is a DNS-1123 label of at
     * most 53 characters. A refused name gets a rename hint with a name the rule accepts, when one
     * is close; [rename] is that name, empty for an accepted name or when no hint fits.
     */
    @ParameterizedTest(name = "[{0}] installable: {1}")
    @CsvSource(
        "a, true, ''",
        "kafka, true, ''",
        "clickhouse-bench, true, ''",
        "a1, true, ''",
        "a-b-9, true, ''",
        "kit--x, true, ''",
        "Kafka, false, kafka",
        "My_Kit, false, my-kit",
        "1kit, false, kit",
        "kit-, false, kit",
        "Cassandra_, false, ''",
        "1-2, false, ''",
    )
    fun installableNameIsADnsLabel(
        name: String,
        installable: Boolean,
        rename: String,
    ) {
        val result = runCatching { requireInstallableKitName(name) }
        val hint = if (rename.isEmpty()) "Rename it" else "Rename it, for example to '$rename'"
        when (installable) {
            true -> assertThat(result.getOrNull()).isEqualTo(name)
            false ->
                assertThat(result.exceptionOrNull())
                    .isInstanceOf(IllegalArgumentException::class.java)
                    .hasMessage("Invalid kit name '$name': $DNS_RULE. $hint")
        }
    }

    @Test
    fun installableNameIsAtMostFiftyThreeCharacters() {
        val longest = "k" + "x".repeat(52)
        assertThat(requireInstallableKitName(longest)).isEqualTo(longest)
        assertThatThrownBy { requireInstallableKitName(longest + "x") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("Invalid kit name '${longest}x': $DNS_RULE. Rename it, for example to '$longest'")
    }

    /** Cleanup, uninstall and create-pvs keep the plain rule, so a directory an older release made is still removable. */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["Kafka", "my_kit", "1kit"])
    fun plainRuleAcceptsNamesThatAreNotDnsLabels(name: String) {
        assertThat(requireKitName(name)).isEqualTo(name)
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
