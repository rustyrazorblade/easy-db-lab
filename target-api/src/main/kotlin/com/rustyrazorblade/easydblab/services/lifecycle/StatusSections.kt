package com.rustyrazorblade.easydblab.services.lifecycle

import com.rustyrazorblade.easydblab.configuration.ClusterState

/**
 * The target's part of `status`: what the provider says about the resources the state records.
 *
 * A binding and not a plugin value, because a section calls the provider's API.
 */
interface StatusSections {
    /** The sections for [state], in the order `status` prints them. */
    fun sections(state: ClusterState): List<StatusSection>
}

/**
 * One titled block of `status` output.
 *
 * @property title the block's heading
 * @property lines the block's lines, as the user reads them
 */
data class StatusSection(
    val title: String,
    val lines: List<String>,
)
