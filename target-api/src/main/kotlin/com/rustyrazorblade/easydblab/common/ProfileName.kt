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
     * [value] in quotes, safe to print and to send in an event: each character that is not safe to print is `?`, so a
     * corrupted file cannot move the cursor, color the terminal or reorder the line, and a value longer than
     * [Constants.ConfigPaths.PROFILE_QUOTED_VALUE_MAX] characters is cut and ends in `...`.
     */
    fun quoted(value: String): String {
        val printable = value.map { if (it.isUnsafeToPrint()) '?' else it }.joinToString("")
        val max = Constants.ConfigPaths.PROFILE_QUOTED_VALUE_MAX
        return "'${if (printable.length > max) "${printable.take(max)}..." else printable}'"
    }

    /**
     * A control character, a format character (a bidi override, a zero-width space) or a line or
     * paragraph separator: each can move or hide text on the line it prints on.
     */
    private fun Char.isUnsafeToPrint(): Boolean =
        isISOControl() ||
            Character.getType(this).toByte() in UNSAFE_TYPES

    private val UNSAFE_TYPES =
        setOf(Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR)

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
