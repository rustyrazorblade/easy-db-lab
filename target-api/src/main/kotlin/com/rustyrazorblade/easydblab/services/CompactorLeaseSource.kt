package com.rustyrazorblade.easydblab.services

/**
 * Where the account compactor's lease is stored: the region of a bucket, and the lease document read
 * in that region.
 *
 * A bucket's region can differ from the profile's, so the lease is read in the region this port
 * names. The destination's Koin module binds it over its object store, and the root module builds
 * the `CompactorLeaseReader` on top of it, so neither the reader nor its binding names a provider.
 */
interface CompactorLeaseSource {
    /** The region [bucket] is in. */
    fun regionOf(bucket: String): String

    /** The lease document in [bucket], read in [region], or null when there is none. */
    fun leaseIn(
        region: String,
        bucket: String,
    ): String?
}
