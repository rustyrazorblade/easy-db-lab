package com.rustyrazorblade.easydblab.services.profilereads.fixtures

import com.rustyrazorblade.easydblab.common.Context

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.ProfilingReadBoundaryTest]:
 * a profile read helper that holds the workspace [Context], whose file methods reach the local disk.
 * It names no denied type, so only the allowlist refuses it. It sits under `services.profilereads`;
 * the test imports it alone.
 */
class ProfilingReadHoldsContext(
    /** The workspace, which a profile read never needs. */
    val context: Context,
)
