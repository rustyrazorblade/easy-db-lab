package com.rustyrazorblade.easydblab.configuration.aws

import com.rustyrazorblade.easydblab.configuration.Infrastructure
import com.rustyrazorblade.easydblab.configuration.Location
import com.rustyrazorblade.easydblab.configuration.TargetInitConfig
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsLocation
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass

/**
 * Registers the AWS [Location], [Infrastructure] and [TargetInitConfig] for the `type` key of
 * `state.json`.
 *
 * `ClusterStateManager` takes the serializers from its caller, so the neutral manager names no AWS
 * type. Each later target adds its own registration beside this one.
 */
val awsStateSerializers: SerializersModule =
    SerializersModule {
        polymorphic(Location::class) {
            subclass(AwsLocation::class)
        }
        polymorphic(Infrastructure::class) {
            subclass(AwsInfrastructure::class)
        }
        polymorphic(TargetInitConfig::class) {
            subclass(AwsInitConfig::class)
        }
    }
