package com.rustyrazorblade.easydblab.services.kit

import org.koin.dsl.module

/**
 * The kit phase services behind `easy-db-lab <kit> <phase>`. The step executor, the probe, the
 * finisher and the releaser reach the cluster, Grafana or the object store, so their holders take
 * suppliers and build them only on the paths that use them.
 */
val kitPhaseModule =
    module {
        factory { KitEnvironmentBuilder(get(), get()) }
        factory { KitWorkloadGuard({ get() }, get()) }
        factory { KitPhaseRunner({ get() }, get(), get(), get()) }
        factory { KitMetricsRegistrar(get(), get()) }
        factory { KitDashboardInstaller(get(), get(), get()) }
        factory { KitEndpointReporter(get(), get()) }
        factory { KitStartFinisher(get(), get(), get(), get()) }
        factory { KitReleaser(get(), get()) }
        factory { KitPhaseWorkflow(get(), get(), get(), { get() }, { get() }, get()) }
    }
