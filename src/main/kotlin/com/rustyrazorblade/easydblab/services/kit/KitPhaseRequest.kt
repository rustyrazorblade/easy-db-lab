package com.rustyrazorblade.easydblab.services.kit

import com.rustyrazorblade.easydblab.configuration.ClusterState
import java.io.File

/**
 * One invocation of a kit phase (`easy-db-lab <kit> <phase>`): what the kit phase services need
 * from the command.
 *
 * The cluster state comes from [stateSource] and is read at most once, the first time a service
 * needs it, so a refused start never reads `state.json`, and every check reads one snapshot.
 */
class KitPhaseRequest(
    val kit: KitDirectory,
    val requestedPhase: String,
    stateSource: Lazy<ClusterState>,
    val workspace: File,
    val backupName: String,
    val runtimeArgs: Map<String, String>,
) {
    /** The cluster state snapshot; the first read loads it. */
    val state: ClusterState by stateSource
}
