package com.rustyrazorblade.easydblab.kernel

/**
 * Manages lifecycle of closeable resources across the application.
 *
 * Resources (like CQL sessions, SOCKS proxies) register themselves when created.
 * The CommandExecutor calls [closeAll] after command execution in non-interactive mode,
 * ensuring clean shutdown without requiring each command to handle cleanup explicitly.
 */
interface ResourceManager {
    /**
     * Register a resource for cleanup on application exit.
     */
    fun register(resource: AutoCloseable)

    /**
     * Close all registered resources. Safe to call multiple times.
     */
    fun closeAll()
}
