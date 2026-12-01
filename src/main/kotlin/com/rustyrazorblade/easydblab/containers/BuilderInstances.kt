package com.rustyrazorblade.easydblab.containers

/** One build instance of an AMI build: its id, and its public address when it has one. */
data class BuilderInstance(
    val id: String,
    val publicIp: String?,
)

/**
 * The build instances one AMI build left behind: the live instances in the build region's packer
 * VPC that carry this build's id. A port, so the cleanup decision is tested without a cloud; an
 * adapter is bound to one build's region and id (see [BuildSite.builders]).
 */
interface BuilderInstances {
    /** This build's live instances; empty when the packer VPC or such an instance does not exist. */
    fun list(): List<BuilderInstance>

    /** Terminates [instanceIds]; throws when the provider refuses. */
    fun terminate(instanceIds: List<String>)
}
