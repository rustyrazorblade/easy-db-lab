package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.cyclerootpeer.CycleRootPeerFixture

/**
 * One half of a deliberate cycle that runs through the root package, for
 * [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]. It sits in the root package, and
 * `cyclerootpeer` uses it back, so the test proves the root package counts as a slice of its own.
 */
class CycleRootFixture(
    val peer: CycleRootPeerFixture?,
)
