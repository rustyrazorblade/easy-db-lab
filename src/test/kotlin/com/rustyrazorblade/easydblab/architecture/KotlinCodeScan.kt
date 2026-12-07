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
 * honoured in an ordinary string only, and a char literal such as `'"'` is code. A `${...}` template
 * expression is code up to its matching brace, so a string nested in it is a string, and the scan
 * returns to the enclosing string after it. A backtick-quoted name is kept whole, so an apostrophe
 * or a comment opener in a test name opens nothing. A nested block comment is not tracked, which no source
 * here needs.
 *
 * `build-logic`'s `KotlinCodeScanner` (behind `checkRootTestSdkImports`) reads source the same way
 * but drops string text. It cannot share this class, so a fix to one belongs in both.
 */
object KotlinCodeScan {
    /** Each line of [lines] that holds code, numbered from 0, with its comments removed. */
    fun codeLines(lines: List<String>): List<IndexedValue<String>> {
        val position = Position()
        return lines.withIndex().mapNotNull { (index, line) ->
            val scan = LineScan(line, position)
            scan.run()
            scan.code().takeIf { it.isNotBlank() }?.let { IndexedValue(index, it) }
        }
    }

    /** Where the scanner is between characters. Only a block comment and a raw string span lines. */
    private enum class State { CODE, BLOCK_COMMENT, STRING, RAW_STRING }

    /**
     * Where the scan is, carried from line to line: the current [state], and for each brace open in a
     * template expression, the state its closing brace returns to (a string for the `${` itself,
     * [State.CODE] for a brace inside the expression).
     */
    private class Position {
        var state = State.CODE
        val closingBraces = ArrayDeque<State>()
    }

    /** One line's scan from [position], keeping each character that is code or string text. */
    private class LineScan(
        private val line: String,
        private val position: Position,
    ) {
        private val kept = StringBuilder()
        private var state by position::state
        private val closingBraces = position.closingBraces
        private var i = 0

        fun code(): String = kept.toString().trim()

        /** Scans the line, leaving [position] where the next line starts. */
        fun run() {
            while (i < line.length) {
                when (state) {
                    State.BLOCK_COMMENT -> blockComment()
                    State.STRING -> string()
                    State.RAW_STRING -> rawString()
                    State.CODE -> if (!codeStep()) break
                }
            }
            // An ordinary string cannot span lines; an unterminated one ends with its line.
            if (state == State.STRING) state = State.CODE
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
                at(TEMPLATE_START) -> openTemplate()
                at("\"") -> keep(1).also { state = State.CODE }
                else -> keep(1)
            }
        }

        private fun rawString() {
            when {
                at(RAW_QUOTE) -> keep(RAW_QUOTE.length).also { state = State.CODE }
                at(TEMPLATE_START) -> openTemplate()
                else -> keep(1)
            }
        }

        /** Enters the `${` expression at the cursor; its closing brace returns to this string. */
        private fun openTemplate() {
            closingBraces.addLast(state)
            keep(TEMPLATE_START.length)
            state = State.CODE
        }

        /** A brace in code, tracked only inside a template expression, where braces nest. */
        private fun brace(open: Boolean) {
            keep(1)
            when {
                closingBraces.isEmpty() -> Unit
                open -> closingBraces.addLast(State.CODE)
                else -> state = closingBraces.removeLast()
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
                at("`") -> keep(backtickNameLength())
                at("{") -> brace(open = true)
                at("}") -> brace(open = false)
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

        /**
         * The length of the backtick-quoted name at the cursor, such as a test name, through its
         * closing backtick, or the rest of the line when it has none. An apostrophe or a comment opener in
         * the name opens nothing.
         */
        private fun backtickNameLength(): Int {
            val close = line.indexOf('`', i + 1)
            return if (close < 0) line.length - i else close - i + 1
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
    private const val TEMPLATE_START = "${'$'}{"

    /** The offset of a char literal's closing quote: `'x'` and `'\x'`. */
    private const val CHAR_CLOSE = 2
    private const val ESCAPED_CHAR_CLOSE = 3
}
