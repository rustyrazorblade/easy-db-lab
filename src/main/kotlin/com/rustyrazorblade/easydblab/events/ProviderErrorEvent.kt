package com.rustyrazorblade.easydblab.events

import com.rustyrazorblade.easydblab.kernel.ErrorDescription

/**
 * The one event that reports a failure a provider handler described. It lives in `events`, not
 * `kernel`, because [Event] already depends on the kernel's error types; a kernel function that
 * returned an event would close a cycle between the two packages.
 */
fun ErrorDescription.toEvent(): Event.Command.ProviderError =
    Event.Command.ProviderError(
        provider = provider,
        kind = kind,
        detail = detail,
        remedy = remedy,
        response = response,
    )
