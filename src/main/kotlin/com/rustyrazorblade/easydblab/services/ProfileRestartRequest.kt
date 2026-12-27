package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.ActiveProfile

/**
 * A command's request that the CLI run once more over another profile: `profile setup --name`.
 *
 * The Koin graph is built over one profile, and the services a setup flow uses read that graph, so
 * a command cannot switch the profile itself. Only the composition root may rebuild the graph: it
 * reads [requested] after the command line ran, and runs the CLI again over that profile. The
 * request lives here, in `services`, because `commands` must not import `di` or the root package.
 */
class ProfileRestartRequest {
    /** The profile the CLI must run once more over, or null when no command asked for one. */
    var requested: ActiveProfile? = null
        private set

    /** Asks for one more run over [profile]. A second request in one graph is a defect. */
    fun request(profile: ActiveProfile) {
        check(requested == null) { "a restart over '${requested?.name}' was already requested; this is a defect" }
        requested = profile
    }
}
