package com.rustyrazorblade.easydblab.providers.ssh.fixtures

import com.rustyrazorblade.easydblab.configuration.SshTransport
import com.rustyrazorblade.easydblab.providers.aws.ssm.SsmSshRoute

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * in `providers.ssh` that names an AWS adapter type and the SSH transport enum. It sits under
 * `providers.ssh` so the rule applies to it; the test imports it alone to prove the rule fails on it.
 */
class SshUsesAwsAndTransport(
    val route: SsmSshRoute,
    val transport: SshTransport,
)
