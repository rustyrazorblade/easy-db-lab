package com.rustyrazorblade.easydblab.commands.tracing

import java.util.Locale

/**
 * Makes a string that came from a trace safe to print on a terminal. Any instrumented app, or any
 * client that can write to the tenant's Tempo, sets span names, hosts and attributes, so such a
 * string could carry an escape sequence that clears the screen or rewrites a line, or a line break
 * that forges a tree line or a footer.
 *
 * Every ISO control character (C0, DEL and C1, which covers ESC, CR, LF, TAB and BEL) is replaced
 * by its visible escape, `\u001b` for ESC, so the text stays on one line and still shows what
 * was sent.
 */
object TerminalText {
    /** [text] with every control character written as `\uXXXX`. */
    fun printable(text: String): String =
        if (text.none(Char::isISOControl)) {
            text
        } else {
            buildString(text.length + ESCAPE_GROWTH) {
                text.forEach { char ->
                    if (char.isISOControl()) append(String.format(Locale.ROOT, "\\u%04x", char.code)) else append(char)
                }
            }
        }

    private const val ESCAPE_GROWTH = 16
}
