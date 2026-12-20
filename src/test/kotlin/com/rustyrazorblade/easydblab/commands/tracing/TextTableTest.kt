package com.rustyrazorblade.easydblab.commands.tracing

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** How [TextTable] pads and aligns its columns, so the `tracing` tables line up whatever the values. */
class TextTableTest {
    private val table =
        TextTable(
            listOf(
                TextTable.Column("NAME"),
                TextTable.Column("COUNT", TextTable.Alignment.RIGHT),
                TextTable.Column("NOTE"),
            ),
        )

    @Test
    fun `columns pad to the widest cell, numbers right-aligned, with no trailing spaces`() {
        val rendered = table.render(listOf(listOf("a", "7", ""), listOf("longer-name", "1234", "x")))

        assertThat(rendered).isEqualTo(
            """
            |NAME         COUNT  NOTE
            |a                7
            |longer-name   1234  x
            """.trimMargin(),
        )
    }

    @Test
    fun `a table with no rows is its header`() {
        assertThat(table.render(emptyList())).isEqualTo("NAME  COUNT  NOTE")
    }

    @Test
    fun `a row with the wrong number of cells is refused`() {
        assertThatThrownBy { table.render(listOf(listOf("a", "1"))) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("2 cells")
    }
}
