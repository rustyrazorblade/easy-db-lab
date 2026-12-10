package com.rustyrazorblade.easydblab.configuration.profile

/**
 * One destination's interactive profile setup: it asks for that destination's settings, checks
 * them, and saves the profile.
 *
 * The destination picker (`profile setup`) finds the flow bound under the destination's `type`
 * ([SetupFlowLookup]) and runs it. A flow builds no client and does no I/O until [run].
 */
fun interface ProfileSetupFlow {
    /**
     * Sets up the active profile, prefilled from [saved]: the values the profile already holds, or
     * null for a profile that has never been saved.
     */
    fun run(saved: SavedSetup?)
}
