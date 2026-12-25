package com.rustyrazorblade.easydblab.common

/**
 * The environment variables of this process, as one value that Koin binds.
 *
 * Code that reads a variable takes this instead of calling `System.getenv`, so a test passes the
 * variables it needs and the result does not depend on the shell that started the build.
 * [StartupInputs.fromProcess] builds it from `System.getenv()` once, `StartupProfile` resolves the
 * profile from it, and root's `contextModule` binds that same value.
 *
 * @property values every variable, by name
 */
class ProcessEnvironment(
    val values: Map<String, String>,
) {
    /** The value of the variable [name], or null when it is not set. */
    operator fun get(name: String): String? = values[name]
}
