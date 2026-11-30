package com.rustyrazorblade.easydblab.commands

/**
 * Interface for user prompting, enabling testability through dependency injection.
 * Production code uses ConsolePrompter, while tests can inject a mock implementation.
 */
interface Prompter {
    /**
     * Prompts the user for input.
     *
     * @param question The question to display
     * @param default The default value if user provides empty input
     * @param secret If true, input should be hidden (for passwords)
     * @return The user's response, or default if empty
     */
    fun prompt(
        question: String,
        default: String,
        secret: Boolean = false,
    ): String
}

/**
 * Console-based implementation of Prompter for production use.
 * Reads from the console, hiding the input when it is secret.
 */
class ConsolePrompter : Prompter {
    override fun prompt(
        question: String,
        default: String,
        secret: Boolean,
    ): String = readFromConsole(question, default, secret)
}

private fun readFromConsole(
    question: String,
    default: String,
    secret: Boolean,
): String {
    print("$question [$default]: ")

    var line: String =
        if (secret) {
            System.console()?.readPassword()?.let { String(it) }
                ?: error("Unable to read password from console")
        } else {
            (readlnOrNull() ?: default).trim()
        }

    if (line.equals("")) {
        line = default
    }

    return line
}
