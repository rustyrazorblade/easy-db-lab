package com.rustyrazorblade.easydblab.events

/**
 * An [EventListener] that keeps every event it receives, so a test can assert on what a class emits.
 */
class RecordingEventListener : EventListener {
    private val received = mutableListOf<Event>()

    /** The events received so far, in the order the bus dispatched them. */
    val events: List<Event> get() = received.toList()

    override fun onEvent(envelope: EventEnvelope) {
        received += envelope.event
    }

    override fun close() = Unit
}
