package com.rustyrazorblade.easydblab.di

import com.rustyrazorblade.easydblab.common.ProcessEnvironment
import com.rustyrazorblade.easydblab.configuration.PreviewDestinations
import com.rustyrazorblade.easydblab.configuration.TargetPlugins
import com.rustyrazorblade.easydblab.events.EventJson
import org.koin.dsl.module

/**
 * Binds the [TargetPlugins] registry, loaded once from the classpath, and the one [EventJson] built
 * on its serializers, with the preview gate over the process environment.
 *
 * The profile store, the cluster state and the Redis publishers read their serializers from the
 * registry, so root names no target's serializers. The modules that bind them include this one.
 */
val targetPluginsModule =
    module {
        single { TargetPlugins.load() }
        single { EventJson(get<TargetPlugins>().serializers) }
        single { ProcessEnvironment(System.getenv()) }
        single { PreviewDestinations(get(), get(), get()) }
    }
