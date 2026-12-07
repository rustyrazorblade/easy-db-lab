import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.util.zip.ZipFile

/**
 * Fails when a module's jar breaks one of [ModuleContentRules]: a manifest resource or a reference
 * to a root manifest builder package in any module but root, and, in the provider-neutral module,
 * a provider-named class or package. The message names every offending entry.
 */
abstract class ModuleContentCheck : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val jar: RegularFileProperty

    /** True for `:target-api`, the module that must hold no provider name. */
    @get:Input
    abstract val providerNeutral: Property<Boolean>

    @TaskAction
    fun verify() {
        val problems =
            ZipFile(jar.get().asFile).use { zip ->
                val entries = zip.entries().asSequence().toList()
                val names = entries.map { it.name }
                val builderRefs =
                    entries.filter { it.name.endsWith(".class") }.flatMap { entry ->
                        val text = zip.getInputStream(entry).use { String(it.readBytes(), Charsets.ISO_8859_1) }
                        ModuleContentRules.builderReferences(listOf(text)).map { "${entry.name} references $it" }
                    }
                val providerNamed = if (providerNeutral.get()) ModuleContentRules.providerNamed(names) else emptyList()
                ModuleContentRules.manifestResources(names).map { "manifest resource $it (manifests come from root only)" } +
                    builderRefs.map { "$it (manifests come from root only)" } +
                    providerNamed.map { "provider-named class $it (this module is provider-neutral)" }
            }
        if (problems.isNotEmpty()) {
            throw GradleException("$path found:\n" + problems.joinToString("\n") { "  $it" })
        }
    }
}

/** What a module declares about its own content. */
abstract class ModuleContentExtension {
    /** Set to true in the one provider-neutral module, `:target-api`. */
    abstract val providerNeutral: Property<Boolean>
}

/** The name of the [ModuleContentCheck] task in every module but root. */
const val CHECK_MODULE_CONTENT = "checkModuleContent"
