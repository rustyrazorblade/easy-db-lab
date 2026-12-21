package com.rustyrazorblade.easydblab.configuration

/**
 * [value] as a double-quoted query string, with `\` and `"` escaped and every control character
 * written as an escape: `\n`, `\r` and `\t`, any other C0 control or DEL as `\xNN`, and a C1
 * control as `\uNNNN` (a `\x` escape there would be a lone byte, not UTF-8).
 *
 * This is the one quoting rule the query languages this tool writes (LogQL, TraceQL, PromQL)
 * share: each reads its strings with Go's escapes (`strconv.Unquote`, or PromQL's lexer, which
 * takes the same ones), so a value from the user cannot end the string early, and a newline in a
 * label value is not sent raw, which the parsers refuse. Every builder of a query quotes through it.
 */
fun quoteLabelValue(value: String): String =
    buildString {
        append('"')
        value.forEach { char -> append(escaped(char)) }
        append('"')
    }

private fun escaped(char: Char): String =
    when {
        char == '\\' -> "\\\\"
        char == '"' -> "\\\""
        char == '\n' -> "\\n"
        char == '\r' -> "\\r"
        char == '\t' -> "\\t"
        char.code <= LAST_BYTE_CONTROL && Character.isISOControl(char) -> "\\x%02x".format(char.code)
        Character.isISOControl(char) -> "\\u%04x".format(char.code)
        else -> char.toString()
    }

/** DEL, the last control character a one-byte `\xNN` escape writes; above it a control needs `\uNNNN`. */
private const val LAST_BYTE_CONTROL = 0x7f
