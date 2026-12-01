package com.rustyrazorblade.easydblab.cyclealpha

import com.rustyrazorblade.easydblab.cyclebeta.CycleBetaFixture

/**
 * One half of a deliberate package cycle for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]:
 * `cyclealpha` uses `cyclebeta`, which uses `cyclealpha` back. The test imports the pair alone to prove
 * the cycle rule fails on a cycle between two top-level packages.
 */
class CycleAlphaFixture(
    val beta: CycleBetaFixture?,
)
