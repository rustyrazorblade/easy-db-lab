package com.rustyrazorblade.easydblab.di

import com.rustyrazorblade.easydblab.services.CassandraVersionCheck
import com.rustyrazorblade.easydblab.services.WorkloadLifecycle
import org.koin.dsl.module

/**
 * The support the database start, restart and stop commands share: the workload lifecycle
 * transition (also used by the kit phase services) and the pre-start version check.
 */
val databaseLifecycleModule =
    module {
        factory { WorkloadLifecycle(get(), get()) }
        factory { CassandraVersionCheck(get(), get()) }
    }
