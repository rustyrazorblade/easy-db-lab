package com.rustyrazorblade.easydblab.architecture

/**
 * The code of a Kotlin source with its comments taken out, for the source-scan rules in
 * [PackageBoundaryTest]. ArchUnit reads bytecode and cannot see a string literal's text, so a rule
 * about what a literal holds has to read the source.
 *
 * It is a character scanner, not a parser, and tracks only what decides whether a character is a
 * comment: block comments and KDoc, and line comments, which it drops, and ordinary and raw strings,
 * which it keeps whole. A comment marker inside a string is string text, and every line of a raw
 * string is code, so a `# s3://` YAML comment in a script template is still seen. Escapes are
 * honoured in an ordinary string only, and a char literal such as `'"'` is code. A template
 * expression's nested string is not tracked, and neither is a nested block comment, which no source
 * here needs.
 */
object KotlinCodeScan {
    /** Each line of [lines] that holds code, numbered from 0, with its comments removed. */
    fun codeLines(lines: List<String>): List<IndexedValue<String>> {
        var state = State.CODE
        return lines.withIndex().mapNotNull { (index, line) ->
            val scan = LineScan(line, state)
            state = scan.run()
            scan.code().takeIf { it.isNotBlank() }?.let { IndexedValue(index, it) }
        }
    }

    /** Where the scanner is between characters. Only a block comment and a raw string span lines. */
    private enum class State { CODE, BLOCK_COMMENT, STRING, RAW_STRING }

    /** One line's scan from [start], keeping each character that is code or string text. */
    private class LineScan(
        private val line: String,
        start: State,
    ) {
        private val kept = StringBuilder()
        private var state = start
        private var i = 0

        fun code(): String = kept.toString().trim()

        /** Scans the line and returns the state the next line starts in. */
        fun run(): State {
            while (i < line.length) {
                when (state) {
                    State.BLOCK_COMMENT -> blockComment()
                    State.STRING -> string()
                    State.RAW_STRING -> rawString()
                    State.CODE -> if (!codeStep()) return State.CODE
                }
            }
            // An ordinary string cannot span lines; an unterminated one ends with its line.
            return if (state == State.STRING) State.CODE else state
        }

        private fun at(token: String): Boolean = line.startsWith(token, i)

        private fun blockComment() {
            if (at(BLOCK_END)) {
                state = State.CODE
                i += BLOCK_END.length
            } else {
                i++
            }
        }

        private fun string() {
            when {
                at("\\") -> keep(2)
                at("\"") -> keep(1).also { state = State.CODE }
                else -> keep(1)
            }
        }

        private fun rawString() {
            if (at(RAW_QUOTE)) {
                keep(RAW_QUOTE.length)
                state = State.CODE
            } else {
                keep(1)
            }
        }

        /** One step in code; false when the rest of the line is a line comment. */
        private fun codeStep(): Boolean {
            when {
                at(LINE_COMMENT) -> return false
                at(BLOCK_START) -> {
                    state = State.BLOCK_COMMENT
                    i += BLOCK_START.length
                }
                at(RAW_QUOTE) -> keep(RAW_QUOTE.length).also { state = State.RAW_STRING }
                at("\"") -> keep(1).also { state = State.STRING }
                at("'") -> keep(charLiteralLength())
                else -> keep(1)
            }
            return true
        }

        /** The length of the char literal at the cursor (`'x'` or `'\x'`), or 1 for a lone quote. */
        private fun charLiteralLength(): Int {
            val escaped = line.getOrNull(i + 1) == '\\'
            val close = i + if (escaped) ESCAPED_CHAR_CLOSE else CHAR_CLOSE
            return if (line.getOrNull(close) == '\'') close - i + 1 else 1
        }

        private fun keep(count: Int) {
            val end = minOf(i + count, line.length)
            kept.append(line, i, end)
            i = end
        }
    }

    private const val RAW_QUOTE = "\"\"\""
    private const val BLOCK_START = "/*"
    private const val BLOCK_END = "*/"
    private const val LINE_COMMENT = "//"

    /** The offset of a char literal's closing quote: `'x'` and `'\x'`. */
    private const val CHAR_CLOSE = 2
    private const val ESCAPED_CHAR_CLOSE = 3
}
