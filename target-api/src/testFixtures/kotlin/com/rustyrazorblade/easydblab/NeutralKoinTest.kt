package com.rustyrazorblade.easydblab

import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.api.io.TempDir
import org.koin.core.module.Module
import org.koin.test.KoinTest
import org.koin.test.junit5.KoinTestExtension
import java.io.File

/**
 * The Koin test base that names no provider: a fresh Koin per test over [coreTestModules] and
 * [additionalTestModules], with a per-test [tempDir]. Its core is the neutral output and event bus
 * modules. The root module's `BaseKoinTest` replaces the core with its context, profile and AWS
 * mocks; a provider module's tests extend this base directly. It is `open`, not `abstract`, because
 * it declares no abstract member.
 */
open class NeutralKoinTest : KoinTest {
    @TempDir
    lateinit var tempDir: File

    /** The modules every test of this base starts with. */
    protected open fun coreTestModules(): List<Module> = listOf(NeutralTestModules.outputModule(), NeutralTestModules.eventBusModule())

    /** The modules one test class adds on top of [coreTestModules]. */
    protected open fun additionalTestModules(): List<Module> = emptyList()

    @JvmField
    @RegisterExtension
    val koinTestExtension =
        KoinTestExtension.create {
            modules(coreTestModules() + additionalTestModules())
        }
}
