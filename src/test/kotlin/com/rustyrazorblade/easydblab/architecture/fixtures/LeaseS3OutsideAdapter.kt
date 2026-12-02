package com.rustyrazorblade.easydblab.architecture.fixtures

import com.rustyrazorblade.easydblab.compactorlease.aws.S3ConditionalObjects

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * outside the adapters that names the lease agent's S3 adapter. The test imports it alone to prove the
 * rule fails on it.
 */
@Suppress("unused")
class LeaseS3OutsideAdapter(
    val objects: S3ConditionalObjects,
)
