package com.rustyrazorblade.easydblab.providers.ssh

/**
 * A transport could not reach a node's SSH yet, and may when asked again: the node is still
 * booting, or the route to it is not ready. Each transport throws its own subtype (the `ssm`
 * transport throws one when its port forward exits before it is ready), so code that waits for a
 * node names this type and never a provider type.
 *
 * It is unchecked on purpose. resilience4j's `decorateSupplier` and `decorateRunnable` catch only
 * [RuntimeException], so a checked exception would bypass the SSH retries and abort on the first
 * attempt.
 */
open class SshNotReadyException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
