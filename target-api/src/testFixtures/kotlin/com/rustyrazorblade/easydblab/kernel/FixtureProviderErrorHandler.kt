package com.rustyrazorblade.easydblab.kernel

/**
 * A failure from a stand-in provider, of the given [kind]. A test that checks how a command or the
 * failure reporter treats a provider failure throws this, so it needs no cloud SDK type.
 */
class FixtureProviderFailure(
    val kind: ProviderErrorKind,
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * The stand-in provider's [ProviderErrorHandler]: it claims a [FixtureProviderFailure] by type, as a
 * real provider's handler claims its SDK's exceptions, and nothing else.
 */
object FixtureProviderErrorHandler : ProviderErrorHandler {
    /** The provider name the handler's descriptions carry. */
    const val PROVIDER = "Fixture"

    /** The remedy the handler's descriptions carry. */
    const val REMEDY = "Fix the fixture provider."

    override fun describe(error: Throwable): ErrorDescription? =
        (error as? FixtureProviderFailure)?.let {
            ErrorDescription(PROVIDER, it.kind, it.message.orEmpty(), REMEDY)
        }
}
