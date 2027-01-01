package com.rustyrazorblade.easydblab.configuration.aws

import com.rustyrazorblade.easydblab.configuration.TargetPlugin
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsDestination
import com.rustyrazorblade.easydblab.configuration.profile.aws.awsProfileSerializers
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.plus
import org.koin.core.module.Module
import org.koin.dsl.module

/**
 * The AWS target as the core's [com.rustyrazorblade.easydblab.configuration.TargetPlugins] registry
 * finds it, through this module's `META-INF/services` entry.
 *
 * It registers the AWS destination for `profile.yaml` and the AWS location, infrastructure and init
 * settings for `state.json`. It has no events of its own yet: the AWS domains are still sealed in
 * `Event` until they move out. Root still binds the AWS setup flow, so [setupModule] is empty.
 */
class AwsTargetPlugin : TargetPlugin {
    override val type: String = AwsDestination.TYPE

    override val displayName: String = AwsDestination.DISPLAY_NAME

    override val complete: Boolean = true

    override val initAvailable: Boolean = true

    override val isVm: Boolean = true

    override val serializers: SerializersModule = awsProfileSerializers + awsStateSerializers

    override fun setupModule(): Module = module {}
}
