package com.rustyrazorblade.easydblab.configuration.eks

import com.rustyrazorblade.easydblab.configuration.Infrastructure
import com.rustyrazorblade.easydblab.configuration.Location
import com.rustyrazorblade.easydblab.configuration.TargetInitConfig
import com.rustyrazorblade.easydblab.configuration.profile.Destination
import com.rustyrazorblade.easydblab.configuration.profile.ShownSetting
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsCredentials
import com.rustyrazorblade.easydblab.configuration.profile.aws.shownForm
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass

/**
 * The AWS EKS destination: clusters run on EKS in one region of the account the credentials reach.
 *
 * It holds the one account resource setup creates per profile, the account bucket. The bucket is
 * blank from the first save until setup creates it, so a blank bucket means setup has not finished.
 *
 * @property accountBucket the profile's account bucket for images, builds and observability data; blank until created
 */
@Serializable
@SerialName(AwsEksDestination.TYPE)
data class AwsEksDestination(
    override val location: AwsEksLocation,
    val credentials: AwsCredentials,
    val accountBucket: String = "",
) : Destination {
    override val kind: String
        get() = TYPE

    override val displayName: String
        get() = DISPLAY_NAME

    override val shown: List<ShownSetting>
        get() =
            listOf(
                ShownSetting("region", location.region),
                ShownSetting("credentials", credentials.shownForm),
                ShownSetting("accountBucket", accountBucket.ifBlank { "(not made yet)" }),
            )

    companion object {
        /** The `type` of an AWS EKS destination in the profile file. */
        const val TYPE = "aws-eks"

        /** How setup and `profile show` name the destination. */
        const val DISPLAY_NAME = "AWS EKS"
    }
}

/**
 * Where in AWS an EKS profile's clusters run. A class of its own, not the VM target's location, so a
 * workspace made on one target never matches a profile of the other.
 */
@Serializable
@SerialName(AwsEksLocation.TYPE)
data class AwsEksLocation(
    override val region: String,
) : Location {
    override val displayName: String
        get() = "$TYPE $region"

    companion object {
        /** The `type` of an AWS EKS location in `state.json`. */
        const val TYPE = "aws-eks"
    }
}

/** Registers the AWS EKS destination for the `type` key of the profile file. */
val awsEksProfileSerializers: SerializersModule =
    SerializersModule {
        polymorphic(Destination::class) {
            subclass(AwsEksDestination::class)
        }
    }

/**
 * Registers the AWS EKS location, infrastructure and init settings for the `type` key of
 * `state.json`.
 */
val awsEksStateSerializers: SerializersModule =
    SerializersModule {
        polymorphic(Location::class) {
            subclass(AwsEksLocation::class)
        }
        polymorphic(Infrastructure::class) {
            subclass(AwsEksInfrastructure::class)
        }
        polymorphic(TargetInitConfig::class) {
            subclass(AwsEksInitConfig::class)
        }
    }
