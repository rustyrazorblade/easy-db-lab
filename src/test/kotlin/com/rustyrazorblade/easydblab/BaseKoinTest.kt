package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.common.Context
import org.koin.core.module.Module
import org.koin.test.get

/**
 * The base of every Koin-backed test in the root module: [NeutralKoinTest] with the root core
 * modules (the test context, the profile, the AWS mocks and the SSH fakes) in place of the neutral
 * core. It starts Koin per test with those plus the test class's [additionalTestModules], and gives
 * each test its own [tempDir] workspace.
 *
 * It and the other test bases are `open`, not `abstract`, because they declare no abstract member.
 */
open class BaseKoinTest : NeutralKoinTest() {
    protected val context: Context
        get() = get()

    override fun coreTestModules(): List<Module> = TestModules.coreTestModules(tempDir)
}
