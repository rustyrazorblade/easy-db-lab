package com.rustyrazorblade.easydblab.events

import com.rustyrazorblade.easydblab.configuration.FixtureTargetPlugin
import com.rustyrazorblade.easydblab.configuration.TargetPlugins
import com.rustyrazorblade.easydblab.di.eventBusModule
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/**
 * The [EventBus] that [eventBusModule] builds, on a real Redis: a target's own event reaches the
 * channel, so the bus writes with the [EventJson] built on the registry, not on a module that holds
 * no target's events. Only the Redis endpoint and the registry are replaced; the registry holds a
 * stand-in target, because the real targets register no event of their own yet.
 */
class EventBusModuleRedisTest {
    @Test
    fun `the bus that Koin builds publishes a target's own event to Redis`() {
        RedisTestSupport.newContainer().use { redis ->
            redis.start()
            val plugins = TargetPlugins(listOf(FixtureTargetPlugin(isVm = true)))
            val endpoint = RedisEndpoint.parse(RedisTestSupport.url(redis, CHANNEL))
            val replaced =
                module {
                    single<RedisConfiguration> { RedisConfiguration.Configured(endpoint) }
                    single { plugins }
                }
            val app = koinApplication { modules(eventBusModule, replaced) }
            val bus = app.koin.get<EventBus>()
            val event = FixtureProviderEvent("api0", attempt = 3)

            try {
                val messages = RedisTestSupport.collect(redis, CHANNEL, expected = 1) { bus.emit(event) }

                assertThat(messages.map { EventJson(plugins.serializers).decode(it).event }).containsExactly(event)
            } finally {
                bus.close()
                app.close()
            }
        }
    }

    private companion object {
        /** The channel the test publishes on and reads from. */
        const val CHANNEL = "module-events"
    }
}
