package com.rustyrazorblade.easydblab.configuration.profile

/**
 * One destination's interactive profile setup: the destination part. It asks for that destination's
 * own settings, checks them, saves the profile and creates the resources the destination needs.
 *
 * The picker (`profile setup`) runs a profile's setup in this order, and the flow asks no shared
 * question:
 * 1. For a new profile, the destination picker, then the flow's [welcome].
 * 2. The owner's email, saved before the flow runs; the flow receives it in [DestinationSetup].
 * 3. The flow's [run]: its questions, its checks and its resources.
 * 4. Only when the target is a VM ([com.rustyrazorblade.easydblab.configuration.TargetPlugin.isVm]),
 *    the AxonOps and Tailscale questions.
 *
 * A destination part must not write the AxonOps or Tailscale settings: the shared part reads them from
 * the snapshot taken before the part ran, and a write by the part would be overwritten.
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
     * Sets up the destination part of the active profile: [setup] holds the email the shared part
     * collected and the values the profile already holds. The email is saved into a saved profile
     * already; for a new profile the flow's first save must write [DestinationSetup.email], or the
     * email is lost and asked again on the next run.
     */
    fun run(setup: DestinationSetup)
}

/**
 * What the shared part of profile setup hands the destination part.
 *
 * @property email the owner's email, already asked for; the flow saves it into a new profile with
 *   its first save, and never asks for it. A saved profile already holds it
 * @property saved the values the profile already holds, to prefill from, or null for a profile that
 *   has never been saved and for one that starts again (`profile setup --overwrite`)
 * @property replaced the values of the saved profile that `profile setup --overwrite` replaces, or
 *   null when nothing is replaced. They are never prefilled: a flow reads them to decide what of
 *   the old profile's account resources the new profile keeps
 */
data class DestinationSetup(
    val email: String,
    val saved: SavedSetup?,
    val replaced: SavedSetup? = null,
)
