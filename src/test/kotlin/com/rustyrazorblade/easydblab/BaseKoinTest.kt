package com.rustyrazorblade.easydblab

import com.rustyrazorblade.easydblab.common.Context
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.api.io.TempDir
import org.koin.core.module.Module
import org.koin.test.KoinTest
import org.koin.test.get
import org.koin.test.junit5.KoinTestExtension
import java.io.File

/**
 * The base of every Koin-backed test: it starts Koin per test with the core test modules plus the
 * test class's [additionalTestModules], and gives each test its own [tempDir] workspace.
 *
 * It is `open`, not `abstract`, because it has no member a subclass must supply (detekt's
 * UnnecessaryAbstractClass). It is only ever extended, never used on its own.
 */
open class BaseKoinTest : KoinTest {
    @TempDir
    lateinit var tempDir: File

    protected val context: Context
        get() = get()

    protected open fun coreTestModules(): List<Module> = TestModules.coreTestModules(tempDir)

    protected open fun additionalTestModules(): List<Module> = emptyList()

    @JvmField
    @RegisterExtension
    val koinTestExtension =
        KoinTestExtension.create {
            modules(coreTestModules() + additionalTestModules())
        }
}
