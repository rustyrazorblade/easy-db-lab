package com.rustyrazorblade.easydblab.configuration.setuprules

import com.rustyrazorblade.easydblab.configuration.SetupModuleRules
import com.tngtech.archunit.core.importer.ClassFileImporter
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * The setup-module rules over fixture plugins whose modules break them, so each rule is seen to fail
 * on a plugin that breaks it and pass on one that does not.
 */
class SetupModuleRulesTest {
    private val classes = ClassFileImporter().importPackages(PlainPlugin::class.java.packageName)

    @Test
    fun `a module of plain classes passes both rules`() {
        assertThat(SetupModuleRules.koinComponentsBuilt(classes, PlainPlugin::class.java)).isEmpty()
        assertThat(SetupModuleRules.buildsItsOwnModule(classes, PlainPlugin::class.java)).isTrue()
    }

    @Test
    fun `a KoinComponent built in the module's lambda is named`() {
        assertThat(SetupModuleRules.koinComponentsBuilt(classes, GlobalPlugin::class.java)).containsExactly(GlobalCheck::class.java.name)
    }

    @Test
    fun `a KoinComponent built by constructor reference is named`() {
        assertThat(SetupModuleRules.koinComponentsBuilt(classes, ReferencePlugin::class.java)).containsExactly(GlobalCheck::class.java.name)
    }

    @Test
    fun `a module built in another file fails the second rule and hides its classes from the first`() {
        assertThat(SetupModuleRules.buildsItsOwnModule(classes, ElsewherePlugin::class.java)).isFalse()
        assertThat(SetupModuleRules.koinComponentsBuilt(classes, ElsewherePlugin::class.java)).isEmpty()
    }

    @Test
    fun `a scan that does not hold the plugin class fails`() {
        val empty = ClassFileImporter().importPackages("com.rustyrazorblade.easydblab.no.such.package")

        assertThatThrownBy { SetupModuleRules.koinComponentsBuilt(empty, PlainPlugin::class.java) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining(PlainPlugin::class.java.name)
    }
}
