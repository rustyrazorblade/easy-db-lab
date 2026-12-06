package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.configuration.Host

/**
 * Service for configuring TLS on the container registry.
 *
 * This service handles the generation of self-signed certificates for the container registry
 * and the configuration of both containerd and K3s on cluster nodes to trust those certificates.
 * It enables secure HTTPS communication between Kubernetes nodes and the private registry.
 *
 * The workflow is:
 * 1. Generate a self-signed certificate on the control node
 * 2. Store the certificate in the cluster's object store for distribution
 * 3. Configure containerd and K3s on each node to trust the registry's certificate
 *
 * This must be executed BEFORE K3s starts to ensure K3s picks up the HTTPS registry configuration.
 */
interface RegistryService {
    /**
     * Generates a self-signed TLS certificate on the control node and stores it in [bucket].
     *
     * The certificate is generated with the control node's private IP as the Subject Alternative Name,
     * allowing other nodes to connect to the registry over HTTPS using the private IP address.
     *
     * @param controlHost The control node where the certificate will be generated
     * @param bucket The bucket or container the certificate is stored in
     */
    fun generateAndUploadCert(
        controlHost: Host,
        bucket: String,
    )

    /**
     * Configures containerd and K3s on a node to trust the registry's TLS certificate.
     *
     * Installs the CA certificate from [bucket] in containerd's certificate directory for the
     * registry host. Also configures K3s registries.yaml with the HTTPS registry endpoint.
     * Restarts containerd if running.
     *
     * @param host The node to configure
     * @param registryHost The private IP address of the registry (control node)
     * @param bucket The bucket or container holding the CA certificate
     */
    fun configureTlsOnNode(
        host: Host,
        registryHost: String,
        bucket: String,
    )
}
