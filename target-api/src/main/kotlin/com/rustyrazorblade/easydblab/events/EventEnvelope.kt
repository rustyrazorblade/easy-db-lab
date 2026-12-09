package com.rustyrazorblade.easydblab.events

import kotlinx.serialization.Serializable

/**
 * Envelope wrapping a domain event with metadata.
 *
 * Created by [EventBus] at dispatch time: callers emit events via `eventBus.emit(event)` and the
 * bus reads [EventContext] for the command name and adds the timestamp.  The one other builder is
 * `RedisSamplePublisher`, which publishes `Metrics.Sample` to Redis without the bus and builds the
 * same envelope the same way.  [EventJson] writes and reads it.
 *
 * @property event The domain event
 * @property timestamp ISO-8601 timestamp of when the event was emitted
 * @property commandName The innermost executing CLI command, or null for system events
 */
@Serializable
data class EventEnvelope(
    val event: Event,
    val timestamp: String,
    val commandName: String? = null,
)
