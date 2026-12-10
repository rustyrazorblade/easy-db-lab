package com.rustyrazorblade.easydblab.output

import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.kernel.CommandFailedException

/**
 * The prompts every destination's profile setup shares: the owner's email, a value asked only when
 * the saved profile lacks it, a value shown masked for review, and a question asked again until its
 * answer is accepted.
 *
 * Each destination's setup flow builds its own prompts from these, so one wording and one masking
 * rule hold for all of them.
 */
class SetupPrompts(
    private val prompter: Prompter,
    private val eventBus: EventBus,
) {
    /** The owner's email: [saved] when the profile holds one, else asked. The tags note is shown either way. */
    fun email(saved: String?): String {
        eventBus.emit(Event.Setup.EmailPromptInfo)
        return promptIfMissing(saved, PromptField(EMAIL_QUESTION, ""))
    }

    /**
     * [saved] when the profile holds the value, else the answer to [field]. A [PromptField.skippable]
     * field with no default is not asked and reads as blank.
     */
    fun promptIfMissing(
        saved: String?,
        field: PromptField,
    ): String =
        when {
            saved != null -> saved
            field.skippable && field.default.isEmpty() -> ""
            else -> prompter.prompt(field.prompt, field.default, field.secret)
        }

    /**
     * Asks for a new value of [fieldName], showing [currentValue] masked (`m****`, or `(not set)`).
     * A blank answer keeps [currentValue].
     */
    fun promptForUpdate(
        fieldName: String,
        currentValue: String,
        secret: Boolean = false,
    ): String = prompter.prompt("$fieldName? [${maskValue(currentValue)}]", "", secret).ifEmpty { currentValue }

    /**
     * Asks [question] until [check] accepts the answer, at most [attempts] times. Each answer [check]
     * rejects is reported with its reason.
     *
     * @throws CommandFailedException naming [question] and the last answer when no answer is accepted
     */
    fun <T : Any> askUntilValid(
        question: String,
        default: String,
        attempts: Int = DEFAULT_ATTEMPTS,
        check: (String) -> Answer<T>,
    ): T {
        require(attempts > 0) { "attempts must be positive, was $attempts" }
        var last = ""
        repeat(attempts) { index ->
            last = prompter.prompt(question, default)
            when (val answer = check(last)) {
                is Answer.Accepted -> return answer.value
                is Answer.Rejected -> eventBus.emit(Event.Setup.AnswerNotAccepted(question, last, answer.reason, index + 1, attempts))
            }
        }
        eventBus.emit(Event.Setup.PromptAttemptsExhausted(question, last, attempts))
        throw CommandFailedException("No accepted answer to \"$question\" in $attempts tries; the last one was '$last'")
    }

    /** What [askUntilValid]'s check made of one answer. */
    sealed interface Answer<out T : Any> {
        /** The answer is accepted as [value]. */
        data class Accepted<out T : Any>(
            val value: T,
        ) : Answer<T>

        /** The answer is not accepted, for [reason]; the question is asked again. */
        data class Rejected(
            val reason: String,
        ) : Answer<Nothing>
    }

    companion object {
        /** How many answers [askUntilValid] reads before it gives up. */
        const val DEFAULT_ATTEMPTS = 3

        /** The email question. */
        const val EMAIL_QUESTION = "What's your email?"

        /** [value] for display: its first character and four asterisks, or `(not set)` when it is empty. */
        fun maskValue(value: String): String = if (value.isEmpty()) "(not set)" else "${value[0]}****"
    }
}

/**
 * One value a setup flow asks for.
 *
 * @property prompt the question
 * @property default the answer a blank input gives
 * @property secret whether the input is hidden
 * @property skippable whether a missing value with no [default] is left blank instead of asked
 */
data class PromptField(
    val prompt: String,
    val default: String,
    val secret: Boolean = false,
    val skippable: Boolean = false,
)
