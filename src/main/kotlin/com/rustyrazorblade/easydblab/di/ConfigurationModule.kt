package com.rustyrazorblade.easydblab.di

import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.configuration.CLUSTER_STATE
import com.rustyrazorblade.easydblab.configuration.ClusterStateFormat
import com.rustyrazorblade.easydblab.configuration.ClusterStateManager
import com.rustyrazorblade.easydblab.configuration.LegacyTargetRead
import com.rustyrazorblade.easydblab.configuration.TargetPlugins
import org.koin.dsl.module

/**
 * Koin module for configuration-related dependencies.
 *
 * The [ClusterStateFormat] registers each target's types for the `type` key of `state.json`, from the
 * [TargetPlugins] registry, and reads a file from before the target was recorded with
 * [LegacyTargetRead], which names the active profile.
 */
val configurationModule =
    module {
        includes(targetPluginsModule)

        single { ClusterStateFormat(get<TargetPlugins>().serializers, LegacyTargetRead { get<Context>().profile }) }
        single { ClusterStateManager(get<Context>().workspaceFile(CLUSTER_STATE), get<ClusterStateFormat>()) }
    }
