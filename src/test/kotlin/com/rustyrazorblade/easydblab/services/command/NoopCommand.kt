package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.kernel.PicoCommand

/** A command that does nothing; a gate test checks the gate, not the command. */
class NoopCommand : PicoCommand {
    override fun execute() {
        // Nothing: the gate is under test.
    }
}

/** A call for [annotations] whose nested runner fails: a gate that runs no other command never calls it. */
fun callFor(annotations: List<Annotation>): GateCall = GateCall(NoopCommand(), annotations) { error("this gate runs no other command") }

/** Every event [eventBus] emits from now on, in order. */
fun recordEvents(eventBus: EventBus): List<Event> {
    val events = mutableListOf<Event>()
    eventBus.addListener(
        object : EventListener {
            override fun onEvent(envelope: EventEnvelope) {
                events += envelope.event
            }

            override fun close() = Unit
        },
    )
    return events
}

/** The exit a gate test passes: it throws [ExitCalled], as the test graph's does. */
val throwingExit = ProcessExit { throw ExitCalled(it) }
