package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.common.Context
import com.rustyrazorblade.easydblab.providers.ssh.SSHConfiguration
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.test.get

/**
 * The base of every Koin-backed test in the AWS module: [NeutralKoinTest] with the neutral output
 * and event bus, plus the test context, the real test profile store and the AWS bindings over mocked
 * SDK clients from [AwsTestModules]. It is the AWS module's counterpart of root's `BaseKoinTest`,
 * which this module cannot see.
 */
open class AwsKoinTest : NeutralKoinTest() {
    protected val context: Context
        get() = get()

    override fun coreTestModules(): List<Module> =
        super.coreTestModules() +
            listOf(
                AwsTestModules.contextModule(tempDir),
                AwsTestModules.awsModule(),
                module { single<SSHConfiguration> { TestSshConfiguration } },
            )

    /** An SSH configuration whose key path names no real file; no test here opens a connection. */
    private object TestSshConfiguration : SSHConfiguration {
        override val keyPath = "test"
    }
}
