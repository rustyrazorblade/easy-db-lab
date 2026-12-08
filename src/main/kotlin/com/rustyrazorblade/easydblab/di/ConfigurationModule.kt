package com.rustyrazorblade.easydblab.di

import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.InitConfigCodec
import com.rustyrazorblade.easydblab.configuration.aws.FlatInitConfigCodec
import org.koin.dsl.module

/**
 * Koin module for configuration-related dependencies.
 *
 * The cluster's target supplies the [InitConfigCodec] that writes its init settings into
 * `state.json`; today that is AWS's [FlatInitConfigCodec].
 */
val configurationModule =
    module {
        single<InitConfigCodec> { FlatInitConfigCodec() }
        single { ClusterStateManager(get<Context>().workspaceFile(CLUSTER_STATE), get<InitConfigCodec>()) }
    }
