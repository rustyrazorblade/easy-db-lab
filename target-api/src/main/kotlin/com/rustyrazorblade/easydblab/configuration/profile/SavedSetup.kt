package com.rustyrazorblade.easydblab.configuration.profile

/**
 * The values a saved profile holds, as profile setup reads them: raw, so a value that does not
 * decode reaches setup to be reported and asked again.
 *
 * Both file formats arrive in one shape: [paths] are always keyed as in `profile.yaml`
 * (`destination.location.region`), and an earlier `settings.yaml` is converted to them by its
 * [LegacyProfileReader.setupPaths].
 *
 * @property type the destination type the file names, such as `aws`, or null when it names none (a
 *   destination that is not a map, or a `type` that is not a scalar). Setup then picks a destination
 *   as it does for a new profile, and keeps the other values
 * @property paths every scalar value, keyed by its dotted path
 */
data class SavedSetup(
    val type: String?,
    val paths: Map<String, String>,
) {
    companion object {
        /** The dotted path of the destination's type. */
        const val DESTINATION_TYPE_PATH = "destination.type"

        /** The values [paths] hold, with the type read from [DESTINATION_TYPE_PATH]. */
        fun of(paths: Map<String, String>): SavedSetup = SavedSetup(paths[DESTINATION_TYPE_PATH], paths)
    }
}
