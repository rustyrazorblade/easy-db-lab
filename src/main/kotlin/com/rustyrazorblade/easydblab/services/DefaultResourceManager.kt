package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.runCatchingException
import com.rustyrazorblade.easydblab.kernel.ResourceManager
import io.github.oshai.kotlinlogging.KotlinLogging
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Thread-safe implementation using ConcurrentLinkedQueue.
 */
class DefaultResourceManager : ResourceManager {
    companion object {
        private val log = KotlinLogging.logger {}
    }

    private val resources = ConcurrentLinkedQueue<AutoCloseable>()

    override fun register(resource: AutoCloseable) {
        log.debug { "Registering resource for cleanup: ${resource::class.simpleName}" }
        resources.add(resource)
    }

    override fun closeAll() {
        log.debug { "Closing ${resources.size} registered resources" }
        while (true) {
            val resource = resources.poll() ?: break
            // AutoCloseable.close may throw any Exception; one that fails must not stop the others closing.
            log.debug { "Closing resource: ${resource::class.simpleName}" }
            runCatchingException { resource.close() }
                .onFailure { log.warn(it) { "Error closing resource: ${resource::class.simpleName}" } }
        }
    }
}
