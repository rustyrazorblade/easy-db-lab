package com.rustyrazorblade.easydblab.kits

import com.rustyrazorblade.easydblab.BaseKoinTest
import com.rustyrazorblade.easydblab.configuration.TemplateService
import com.rustyrazorblade.easydblab.services.ExtensionRegistry
import com.rustyrazorblade.easydblab.services.InstallTemplateResolver
import com.rustyrazorblade.easydblab.services.KitConfig
import com.rustyrazorblade.easydblab.services.KitSourcesProvider
import com.rustyrazorblade.easydblab.services.requireInstallableKitName
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.koin.core.module.Module
import org.koin.dsl.module
import org.koin.test.get

/**
 * `kit install` refuses an instance name that is not a DNS-1123 label of at most 53 characters, so
 * every packaged kit must still install under each name it can take: its own name, `<kit>-<extension>`
 * for every packaged extension, and `<kit>-<target>` for a bench kit aimed at any packaged kit.
 */
class BuiltinKitNameTest : BaseKoinTest() {
    override fun additionalTestModules(): List<Module> =
        listOf(
            module {
                single { TemplateService(get()) }
                single { KitSourcesProvider(get()) }
                single { InstallTemplateResolver(get(), get()) }
            },
        )

    private fun builtinKits(): List<KitConfig> {
        val resolver = get<InstallTemplateResolver>()
        return resolver
            .listAvailableTemplates()
            .mapNotNull { resolver.loadInstallConfig(resolver.resolve(it)) }
            .also { assertThat(it).isNotEmpty() }
    }

    private fun instanceNames(
        kit: KitConfig,
        kitNames: List<String>,
    ): List<String> {
        val extensions =
            kit.extensionArg
                ?.let { ExtensionRegistry.fromClasspath(kit.name).all().keys }
                .orEmpty()
        val targets = kit.targetPrefixedKitRefArg?.let { kitNames }.orEmpty()
        return listOf(kit.name) + (extensions + targets).map { "${kit.name}-$it" }
    }

    @Test
    fun everyPackagedInstanceNameIsInstallable() {
        val kits = builtinKits()
        val names = kits.flatMap { instanceNames(it, kits.map(KitConfig::name)) }

        assertThat(names).contains("postgres-duckdb", "sysbench-postgres")
        assertThat(names).allSatisfy { name ->
            assertThat(runCatching { requireInstallableKitName(name) }.exceptionOrNull())
                .describedAs(name)
                .isNull()
        }
    }
}
