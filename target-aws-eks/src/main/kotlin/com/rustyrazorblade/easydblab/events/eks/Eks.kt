package com.rustyrazorblade.easydblab.events.eks

import com.rustyrazorblade.easydblab.events.Event
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass

/**
 * The EKS target's lifecycle events: the cluster and node group being made and removed, the
 * endpoint update, and the progress of each wait. They are [Event.Provider] events, because a
 * target cannot add to the sealed domains of the neutral module; [eksEventSerializers] registers
 * each under `polymorphic(Event::class)`.
 */
sealed interface Eks : Event.Provider {
    /** `up` asked EKS to make the cluster, whose public endpoint accepts [publicAccessCidrs]. */
    @Serializable
    @SerialName("Eks.ClusterCreating")
    data class ClusterCreating(
        val clusterName: String,
        val publicAccessCidrs: List<String>,
    ) : Eks {
        override fun toDisplayString(): String =
            "Creating EKS cluster $clusterName, its public endpoint open to ${publicAccessCidrs.joinToString(", ")} " +
                "(this takes 10 to 20 minutes)..."
    }

    /** The cluster is active and its API answers at [endpoint]. */
    @Serializable
    @SerialName("Eks.ClusterActive")
    data class ClusterActive(
        val clusterName: String,
        val endpoint: String,
    ) : Eks {
        override fun toDisplayString(): String = "EKS cluster $clusterName is active at $endpoint"
    }

    /** `up` asked EKS to make the node group of [nodeCount] nodes. */
    @Serializable
    @SerialName("Eks.NodeGroupCreating")
    data class NodeGroupCreating(
        val nodeGroupName: String,
        val nodeCount: Int,
    ) : Eks {
        override fun toDisplayString(): String = "Creating EKS node group $nodeGroupName with $nodeCount nodes..."
    }

    /** The node group is active. */
    @Serializable
    @SerialName("Eks.NodeGroupActive")
    data class NodeGroupActive(
        val nodeGroupName: String,
    ) : Eks {
        override fun toDisplayString(): String = "EKS node group $nodeGroupName is active"
    }

    /** The public endpoint is being limited to [publicAccessCidrs], because this machine's address changed. */
    @Serializable
    @SerialName("Eks.EndpointUpdating")
    data class EndpointUpdating(
        val clusterName: String,
        val publicAccessCidrs: List<String>,
    ) : Eks {
        override fun toDisplayString(): String =
            "Updating the public endpoint of EKS cluster $clusterName to ${publicAccessCidrs.joinToString(", ")}..."
    }

    /** `down` asked EKS to delete the cluster. */
    @Serializable
    @SerialName("Eks.ClusterDeleting")
    data class ClusterDeleting(
        val clusterName: String,
    ) : Eks {
        override fun toDisplayString(): String = "Deleting EKS cluster $clusterName..."
    }

    /** The cluster is gone. */
    @Serializable
    @SerialName("Eks.ClusterDeleted")
    data class ClusterDeleted(
        val clusterName: String,
    ) : Eks {
        override fun toDisplayString(): String = "EKS cluster $clusterName deleted"
    }

    /** `down` asked EKS to delete the node group. */
    @Serializable
    @SerialName("Eks.NodeGroupDeleting")
    data class NodeGroupDeleting(
        val nodeGroupName: String,
    ) : Eks {
        override fun toDisplayString(): String = "Deleting EKS node group $nodeGroupName..."
    }

    /** The node group is gone. */
    @Serializable
    @SerialName("Eks.NodeGroupDeleted")
    data class NodeGroupDeleted(
        val nodeGroupName: String,
    ) : Eks {
        override fun toDisplayString(): String = "EKS node group $nodeGroupName deleted"
    }

    /**
     * One look of a wait that has not ended.
     *
     * @property resource what is waited for, such as `cluster edl-eks-demo-1a2b3c4d`
     * @property state the state EKS reported, or `present` for a wait until gone
     * @property elapsedSeconds how long the wait has run
     */
    @Serializable
    @SerialName("Eks.WaitProgress")
    data class WaitProgress(
        val resource: String,
        val state: String,
        val elapsedSeconds: Long,
    ) : Eks {
        override fun toDisplayString(): String = "Waiting for $resource: $state (${elapsedSeconds}s)"
    }
}

/** Registers every [Eks] event for the `type` key of an event envelope. */
val eksEventSerializers: SerializersModule =
    SerializersModule {
        polymorphic(Event::class) {
            subclass(Eks.ClusterCreating::class)
            subclass(Eks.ClusterActive::class)
            subclass(Eks.NodeGroupCreating::class)
            subclass(Eks.NodeGroupActive::class)
            subclass(Eks.EndpointUpdating::class)
            subclass(Eks.ClusterDeleting::class)
            subclass(Eks.ClusterDeleted::class)
            subclass(Eks.NodeGroupDeleting::class)
            subclass(Eks.NodeGroupDeleted::class)
            subclass(Eks.WaitProgress::class)
        }
    }
