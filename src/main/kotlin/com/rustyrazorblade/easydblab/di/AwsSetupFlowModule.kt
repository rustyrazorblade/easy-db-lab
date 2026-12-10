package com.rustyrazorblade.easydblab.di

import com.rustyrazorblade.easydblab.commands.profile.AwsProfileSetupFlow
import com.rustyrazorblade.easydblab.configuration.profile.ProfileSetupFlow
import com.rustyrazorblade.easydblab.configuration.profile.aws.AwsDestination
import org.koin.core.qualifier.named
import org.koin.dsl.module

/**
 * Binds the AWS profile setup flow under its destination type, in the root application.
 *
 * It is the one flow bound in the root rather than in its plugin's setup module; the picker's lookup
 * finds it here until it moves into the AWS setup module.
 */
val awsSetupFlowModule =
    module {
        factory<ProfileSetupFlow>(named(AwsDestination.TYPE)) { AwsProfileSetupFlow() }
    }
