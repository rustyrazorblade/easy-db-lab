package com.rustyrazorblade.easydblab.providers.docker

/**
 * Provider interface for Docker client instances.
 * Implementations are responsible for creating and configuring Docker clients.
 */
interface DockerClientProvider {
    /**
     * Get a configured Docker client instance.
     *
     * @return A configured DockerClientInterface ready for use
     */
    fun getDockerClient(): DockerClientInterface
}
