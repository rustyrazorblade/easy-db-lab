package com.rustyrazorblade.easydblab.configuration.profile

/**
 * One destination's interactive profile setup: it asks for that destination's settings, checks
 * them, and saves the profile.
 *
 * The destination picker (`profile setup`) finds the flow bound under the destination's `type`
 * ([SetupFlowLookup]) and runs it. A flow builds no client and does no I/O until [welcome] or [run].
 *
 * For a profile whose destination the picker chose, the picker calls [welcome], states the chosen
 * destination, then calls [run]. A flow instance serves one setup.
 */
fun interface ProfileSetupFlow {
    /**
     * Prints what the flow shows before the picker states the chosen destination: its welcome text.
     * A flow that shows nothing there keeps this default.
     */
    fun welcome() = Unit

    /**
     * Sets up the active profile, prefilled from [saved]: the values the profile already holds, or
     * null for a profile that has never been saved.
     */
    fun run(saved: SavedSetup?)
}
