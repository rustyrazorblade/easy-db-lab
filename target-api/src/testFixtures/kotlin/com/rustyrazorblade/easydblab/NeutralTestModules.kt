package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.output.BufferedOutputHandler
import com.rustyrazorblade.easydblab.output.NodeOutput
import com.rustyrazorblade.easydblab.output.NodeOutputTail
import com.rustyrazorblade.easydblab.output.OutputHandler
import com.rustyrazorblade.easydblab.output.RecordingNodeOutput
import org.koin.dsl.module

/**
 * The Koin test modules that name no provider and no root-module type: captured output and an
 * event bus that writes into it. The root module's `TestModules` adds the context, the profile,
 * the AWS mocks and the SSH fakes on top; a provider module's tests use these as they are.
 */
object NeutralTestModules {
    /**
     * A [BufferedOutputHandler] for the output a test asserts on, and a [RecordingNodeOutput] for
     * node lines, bound as both [NodeOutput] and [NodeOutputTail]. Every binding is a single, so all
     * components of one test share them.
     */
    fun outputModule() =
        module {
            single<OutputHandler> { BufferedOutputHandler() }
            single { RecordingNodeOutput() }
            single<NodeOutput> { get<RecordingNodeOutput>() }
            single<NodeOutputTail> { get<RecordingNodeOutput>() }
        }

    /**
     * An [EventBus] whose listener writes each event's display text to the bound [OutputHandler],
     * as an error when the event is one, so a test reads emitted events from the buffered handler.
     */
    fun eventBusModule() =
        module {
            single {
                val outputHandler = get<OutputHandler>()
                EventBus().also { bus ->
                    bus.addListener(
                        object : EventListener {
                            override fun onEvent(envelope: EventEnvelope) {
                                val text = envelope.event.toDisplayString()
                                if (envelope.event.isError()) {
                                    outputHandler.handleError(text)
                                } else {
                                    outputHandler.handleMessage(text)
                                }
                            }

                            override fun close() = Unit
                        },
                    )
                }
            }
        }
}
