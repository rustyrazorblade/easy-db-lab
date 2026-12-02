package com.rustyrazorblade.easydblab.services.fixtures

import com.rustyrazorblade.easydblab.di.KoinModules

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * in `services` that depends on the `di` package. The test imports it alone to prove the rule fails
 * on it.
 */
class ServicesUseDi(
    val modules: KoinModules,
)
