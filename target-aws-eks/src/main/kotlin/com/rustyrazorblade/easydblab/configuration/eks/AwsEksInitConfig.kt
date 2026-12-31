package com.rustyrazorblade.easydblab.configuration.eks

import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.TargetInitConfig
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The init settings of an EKS cluster, recorded under `initConfig.target` with `type` `aws-eks`.
 *
 * The EKS adapter reads only these, so `up` needs nothing of the VM settings in [InitConfig].
 *
 * @property instanceType the database node group's instance type
 * @property nodeCount the node group's minimum, maximum and desired size
 * @property amiType the node group's AMI type, from the instance type's architecture
 * @property zones the zone letters, one subnet each; at least two
 * @property open whether the public endpoint accepts every address, not only this machine's
 * @property tags the user's tags, which go first on every resource
 */
@Serializable
@SerialName(AwsEksInitConfig.TYPE)
data class AwsEksInitConfig(
    val instanceType: String,
    val nodeCount: Int,
    val amiType: String,
    val zones: List<String>,
    val open: Boolean = false,
    val tags: Map<String, String> = emptyMap(),
) : TargetInitConfig {
    override val kind: String
        get() = TYPE

    companion object {
        /** The `type` of EKS init settings in `state.json`. */
        const val TYPE = "aws-eks"
    }
}

/** The EKS settings of this init config, or null when it belongs to another target. */
val InitConfig.eks: AwsEksInitConfig?
    get() = target as? AwsEksInitConfig
