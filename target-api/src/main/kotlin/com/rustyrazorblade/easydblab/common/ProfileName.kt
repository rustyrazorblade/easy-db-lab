package com.rustyrazorblade.easydblab.common

/**
 * The one rule for a profile name, wherever it comes from: a command option, `EASY_DB_LAB_PROFILE`,
 * `state.local.json` or `default-profile`.
 *
 * A profile name is one directory under `profiles/`, as a kit name is one directory under the
 * workspace, so it holds only the kit name characters ([Constants.ConfigPaths.PROFILE_NAME_PATTERN]):
 * no separator, no `..` and no leading dash. Without the rule, `EASY_DB_LAB_PROFILE=../x` would make
 * a directory outside `profiles/`.
 */
object ProfileName {
    /** The rule as the user reads it in a refusal. */
    const val RULE = "letters, digits, '_' and '-', starting with a letter or digit"

    /** True when [name] is a valid profile name. */
    fun isValid(name: String): Boolean = Constants.ConfigPaths.PROFILE_NAME_PATTERN.matches(name)

    /**
     * [value] in quotes, safe to print and to send in an event: each code point that is not safe to
     * print is `?`, so a corrupted file cannot move the cursor, color the terminal or reorder the
     * line. A value longer than [Constants.ConfigPaths.PROFILE_QUOTED_VALUE_MAX] code points is cut
     * there and ends in `...`; the cut never splits a surrogate pair.
     */
    fun quoted(value: String): String {
        val max = Constants.ConfigPaths.PROFILE_QUOTED_VALUE_MAX
        // One past the limit is enough to tell a cut; a huge corrupted file is never decoded whole.
        val codePoints = value.codePoints().limit(max + 1L).toArray()
        val printable =
            buildString {
                codePoints.take(max).forEach { appendCodePoint(if (isUnsafeToPrint(it)) '?'.code else it) }
            }
        return "'$printable${if (codePoints.size > max) "..." else ""}'"
    }

    /**
     * A control (Cc) or format (Cf) code point, such as an escape, a bidi override, a zero-width space
     * or a tag character, a line (Zl) or paragraph (Zp) separator, or a lone surrogate: each can move,
     * hide or break text on the line it prints on.
     */
    private fun isUnsafeToPrint(codePoint: Int): Boolean = Character.getType(codePoint).toByte() in UNSAFE_TYPES

    private val UNSAFE_TYPES =
        setOf(
            Character.CONTROL,
            Character.FORMAT,
            Character.LINE_SEPARATOR,
            Character.PARAGRAPH_SEPARATOR,
            Character.SURROGATE,
        )

    /** Why [value] cannot be used as a profile name, quoted with [quoted]. */
    fun invalidReason(value: String): String = "it names ${quoted(value)}, which is not a valid profile name ($RULE)"
}

/**
 * [name], when it is a valid profile name ([ProfileName]).
 *
 * @throws IllegalArgumentException naming the value and the rule when it is not
 */
fun requireProfileName(name: String): String {
    require(ProfileName.isValid(name)) { "${ProfileName.quoted(name)} is not a valid profile name (${ProfileName.RULE})" }
    return name
}
