package com.rustyrazorblade.easydblab.profiling.fixtures

import com.rustyrazorblade.easydblab.configuration.ClusterState

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * in the profiling package that depends on the configuration package. It sits under `profiling` so the
 * profiling-layer rule applies to it; the test imports it alone to prove the rule fails on it.
 */
class ProfilingUsesConfiguration(
    val state: ClusterState,
)
