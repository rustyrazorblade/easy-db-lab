package com.rustyrazorblade.easydblab.commands.profiling

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import kotlin.math.sign
import kotlin.random.Random

/**
 * [NaturalOrder]: a table of pairs it must order, and the comparator contract (antisymmetric,
 * transitive, zero only for equal names) over random host-like names.
 */
class NaturalOrderTest {
    @ParameterizedTest
    @CsvSource(
        "db2, db10",
        "db9, db100",
        "app1, db1",
        "db, db0",
        "db1a, db1b",
        "db1, db1a",
        "db01, db1",
        "db1-2, db1-10",
        "99999999999999999998, 99999999999999999999",
        "db2, db\u0663",
        "\u0663, \u0664",
        "1\u0663, 2",
        "10, \u0663",
    )
    fun `the first name sorts before the second`(
        first: String,
        second: String,
    ) {
        assertThat(NaturalOrder.compare(first, second)).isNegative()
        assertThat(NaturalOrder.compare(second, first)).isPositive()
    }

    @Test
    fun `it is a total order over random host names`() {
        val random = Random(SEED)
        val names = (0 until 60).map { name(random) }

        names.forEach { a ->
            assertThat(NaturalOrder.compare(a, a)).isZero()
            names.forEach { b ->
                assertThat(NaturalOrder.compare(a, b).sign).isEqualTo(-NaturalOrder.compare(b, a).sign)
                if (a != b) assertThat(NaturalOrder.compare(a, b)).isNotZero()
            }
        }
        val sorted = names.sortedWith(NaturalOrder)
        sorted.zipWithNext().forEach { (a, b) -> assertThat(NaturalOrder.compare(a, b)).isNotPositive() }
        sorted.forEachIndexed { i, a -> sorted.drop(i + 1).forEach { b -> assertThat(NaturalOrder.compare(a, b)).isNotPositive() } }
    }

    private fun name(random: Random): String =
        (0 until random.nextInt(1, 4)).joinToString("") {
            if (random.nextBoolean()) {
                listOf(
                    "db",
                    "app",
                    "-",
                    "a",
                    // ARABIC-INDIC DIGIT THREE: a digit to Char.isDigit, not to the regex's \d.
                    "\u0663",
                ).random(random)
            } else {
                random.nextInt(0, 120).toString().padStart(random.nextInt(1, 4), '0')
            }
        }

    private companion object {
        const val SEED = 1379
    }
}
