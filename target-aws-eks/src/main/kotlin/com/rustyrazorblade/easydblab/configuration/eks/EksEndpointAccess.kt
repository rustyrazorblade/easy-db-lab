package com.rustyrazorblade.easydblab.configuration.eks

import kotlinx.serialization.Serializable

/**
 * The addresses an EKS cluster's public endpoint accepts, recorded by `init`. `init --open` picks
 * [OPEN] and `init --no-open` picks [CALLER]; with neither the cluster gets
 * [EksConstants.DEFAULT_ENDPOINT_ACCESS], so changing the default is one line.
 */
@Serializable
enum class EksEndpointAccess {
    /** This machine's public address only, as a `/32`. */
    CALLER,

    /** Every address. */
    OPEN,
}
