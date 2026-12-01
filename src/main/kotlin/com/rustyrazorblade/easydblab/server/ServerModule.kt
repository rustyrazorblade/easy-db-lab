package com.rustyrazorblade.easydblab.server

import org.koin.dsl.module

/**
 * Koin module for the status types in `server`.
 *
 * `ClusterStatusCollector` builds the status facts that `status` prints and the status server
 * caches. It resolves the services it needs from Koin itself, so the binding lives here, on the
 * `server` side: the services layer never names `server`.
 */
val serverModule =
    module {
        // The status facts `status` prints and the status server caches; it resolves its own services from Koin
        factory { ClusterStatusCollector() }
    }
