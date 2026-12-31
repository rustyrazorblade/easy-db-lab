package com.rustyrazorblade.easydblab.configuration.eks

/**
 * The addresses an EKS cluster's public endpoint accepts. `init --open` picks [OPEN]; without it the
 * cluster gets [EksConstants.DEFAULT_ENDPOINT_ACCESS], so changing the default is one line.
 */
enum class EksEndpointAccess {
    /** This machine's public address only, as a `/32`. */
    CALLER,

    /** Every address. */
    OPEN,
}
