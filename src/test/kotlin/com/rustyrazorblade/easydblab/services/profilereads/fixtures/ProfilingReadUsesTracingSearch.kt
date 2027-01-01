package com.rustyrazorblade.easydblab.services.profilereads.fixtures

import com.rustyrazorblade.easydblab.services.tracing.DurationSortSearch

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.ProfilingReadBoundaryTest]:
 * a profile read helper that holds a tracing class no review has named. It reaches no node, so only
 * the allowlist refuses it. It sits under `services.profilereads`; the test imports it alone.
 */
class ProfilingReadUsesTracingSearch(
    /** An unreviewed helper from outside the allowed packages. */
    val search: DurationSortSearch,
)
