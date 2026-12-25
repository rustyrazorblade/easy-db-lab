package com.rustyrazorblade.easydblab.output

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
 *
 * @param secretReader reads a hidden answer from the interactive terminal; null when the process has
 *   none (its input is a pipe or a file) or the terminal's input ended
 */
class ConsolePrompter(
    private val secretReader: () -> CharArray? = { System.console()?.readPassword() },
) : Prompter {
    /** @throws NoInteractiveTerminalException when [secret] and there is no terminal to read the hidden answer from */
    override fun prompt(
        question: String,
        default: String,
        secret: Boolean,
    ): String {
        print("$question [$default]: ")
        val line =
            when {
                secret -> secretReader()?.let(::String) ?: noTerminal(question)
                else -> (readlnOrNull() ?: default).trim()
            }
        return line.ifEmpty { default }
    }

    /** Ends the prompt's line, so the caller's refusal starts on its own line, and throws. */
    private fun noTerminal(question: String): Nothing {
        println()
        throw NoInteractiveTerminalException(question)
    }
}

/**
 * A hidden answer was asked for, and the process has no interactive terminal to read it from. The
 * caller that knows what was being set up turns it into its own refusal.
 *
 * @property prompt the question that could not be asked
 */
class NoInteractiveTerminalException(
    val prompt: String,
) : IllegalStateException("'$prompt' needs an interactive terminal to read a hidden answer, and this process has none.")
