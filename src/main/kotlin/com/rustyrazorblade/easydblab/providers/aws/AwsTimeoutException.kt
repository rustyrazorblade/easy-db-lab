package com.rustyrazorblade.easydblab.providers.aws

import com.rustyrazorblade.easydblab.exceptions.EasyDBLabException

/**
 * Thrown when an AWS wait does not converge in its timeout ([pollUntilOrTimeout]). It lives with the
 * AWS adapter, the only code that raises it, so the neutral exceptions name no provider.
 */
class AwsTimeoutException(
    message: String,
    cause: Throwable? = null,
) : EasyDBLabException(message, cause)
