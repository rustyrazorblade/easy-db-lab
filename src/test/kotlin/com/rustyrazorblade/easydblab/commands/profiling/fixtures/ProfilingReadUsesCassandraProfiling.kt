package com.rustyrazorblade.easydblab.commands.profiling.fixtures

import com.rustyrazorblade.easydblab.services.CassandraProfilingService

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.ProfilingReadBoundaryTest]:
 * a profiling read command that holds the async-profiler control service, which reaches the nodes
 * over SSH. It sits under `commands.profiling` so both rules select it; the test imports it alone.
 */
class ProfilingReadUsesCassandraProfiling(
    /** The node-side profiler control a read must never touch. */
    val profiling: CassandraProfilingService,
)
