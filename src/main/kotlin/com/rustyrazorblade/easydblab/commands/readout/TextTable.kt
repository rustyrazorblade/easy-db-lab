package com.rustyrazorblade.easydblab.commands.readout

/**
 * The one plain-text table the read-out commands (`tracing`, `profiling`) print: a header row, then one row per entry,
 * each column padded to its widest cell and separated by two spaces. Numbers are right-aligned so
 * their digits line up; everything else is left-aligned. Trailing spaces are dropped from each line.
 *
 * @property columns the table's columns, in print order.
 */
class TextTable(
    private val columns: List<Column>,
) {
    /** One column: its [header] and how its cells line up. */
    data class Column(
        val header: String,
        val alignment: Alignment = Alignment.LEFT,
    )

    /** Which side of its column a cell sits on. */
    enum class Alignment {
        LEFT,
        RIGHT,
    }

    /**
     * The table of [rows], header first, as one string with no trailing newline.
     *
     * @throws IllegalArgumentException when a row has a different number of cells than the table has columns.
     */
    fun render(rows: List<List<String>>): String {
        rows.forEach { row ->
            require(row.size == columns.size) { "A row has ${row.size} cells; the table has ${columns.size} columns: $row" }
        }
        val widths = columns.mapIndexed { index, column -> maxOf(column.header.length, rows.maxOfOrNull { it[index].length } ?: 0) }
        return (listOf(columns.map { it.header }) + rows).joinToString("\n") { line(it, widths) }
    }

    private fun line(
        cells: List<String>,
        widths: List<Int>,
    ): String =
        cells
            .mapIndexed { index, cell ->
                when (columns[index].alignment) {
                    Alignment.LEFT -> cell.padEnd(widths[index])
                    Alignment.RIGHT -> cell.padStart(widths[index])
                }
            }.joinToString(SEPARATOR)
            .trimEnd()

    private companion object {
        const val SEPARATOR = "  "
    }
}
