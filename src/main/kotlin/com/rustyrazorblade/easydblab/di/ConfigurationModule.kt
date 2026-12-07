package com.rustyrazorblade.easydblab.di

import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.aws.FlatInitConfigModule
import org.koin.dsl.module
import com.fasterxml.jackson.databind.Module as JacksonModule

/**
 * Koin module for configuration-related dependencies.
 *
 * The cluster's target supplies the Jackson module that writes its init settings into `state.json`;
 * today that is AWS's [FlatInitConfigModule].
 */
val configurationModule =
    module {
        single<JacksonModule> { FlatInitConfigModule() }
        single { ClusterStateManager(get<Context>().workspaceFile(CLUSTER_STATE), get()) }
    }
