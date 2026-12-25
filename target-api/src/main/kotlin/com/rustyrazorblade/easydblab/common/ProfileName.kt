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
}

/**
 * [name], when it is a valid profile name ([ProfileName]).
 *
 * @throws IllegalArgumentException naming the value and the rule when it is not
 */
fun requireProfileName(name: String): String {
    require(ProfileName.isValid(name)) { "'$name' is not a valid profile name (${ProfileName.RULE})" }
    return name
}
