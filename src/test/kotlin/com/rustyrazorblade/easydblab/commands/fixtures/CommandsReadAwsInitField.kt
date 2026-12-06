package com.rustyrazorblade.easydblab.commands.fixtures

import com.rustyrazorblade.easydblab.configuration.InitConfig
import com.rustyrazorblade.easydblab.configuration.aws.aws

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * in `commands` that reads an AWS init field. It sits outside the AWS adapter packages so the
 * AWS-init-field rule applies to it; the test imports it alone to prove the rule fails on it.
 */
class CommandsReadAwsInitField(
    private val initConfig: InitConfig,
) {
    /** The AMI the cluster was initialised with. */
    fun ami(): String = initConfig.aws.ami
}
