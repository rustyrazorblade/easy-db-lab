package com.rustyrazorblade.easydblab.commands.profiling

/**
 * The order hosts print in: runs of ASCII digits compare as numbers, so `db2` comes before `db10`,
 * and everything else, other scripts' digits included, compares as text. Two names that differ only in leading zeros (`db01`, `db1`)
 * fall back to plain text order, so the order is total and stable.
 */
internal object NaturalOrder : Comparator<String> {
    private val CHUNK = Regex("\\d+|\\D+")

    override fun compare(
        left: String,
        right: String,
    ): Int {
        val leftChunks = CHUNK.findAll(left).map { it.value }.toList()
        val rightChunks = CHUNK.findAll(right).map { it.value }.toList()
        val firstDifference =
            leftChunks
                .zip(rightChunks)
                .map { (a, b) -> compareChunks(a, b) }
                .firstOrNull { it != 0 }
        return firstDifference
            ?: leftChunks.size.compareTo(rightChunks.size).takeIf { it != 0 }
            ?: left.compareTo(right)
    }

    private fun compareChunks(
        a: String,
        b: String,
    ): Int =
        when {
            // The chunk regex's \d is ASCII only, so a digit test here must be too, or the order is not transitive.
            a.first() in '0'..'9' && b.first() in '0'..'9' -> {
                val x = a.trimStart('0')
                val y = b.trimStart('0')
                if (x.length != y.length) x.length.compareTo(y.length) else x.compareTo(y)
            }
            else -> a.compareTo(b)
        }
}
