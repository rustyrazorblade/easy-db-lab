import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import org.gradle.kotlin.dsl.register

/**
 * Proves that one module's `check` runs that module's integration tier.
 *
 * [reachableFromCheck] holds every task path the module's `check` reaches inside the module,
 * directly or not. The task fails, naming the module, when [integrationTestPath] is not among
 * them: a module that took the integration tier out of `check` would otherwise pass `check`
 * without running one container test. The root module's [EveryModuleChecksIntegrationTests] makes
 * sure every module has this task.
 */
abstract class CheckRunsIntegrationTests : DefaultTask() {
    @get:Input
    abstract val integrationTestPath: Property<String>

    @get:Input
    abstract val reachableFromCheck: ListProperty<String>

    @TaskAction
    fun verify() {
        val expected = integrationTestPath.get()
        if (expected !in reachableFromCheck.get()) {
            throw GradleException("check does not run $expected")
        }
    }
}

/** The name of the [CheckRunsIntegrationTests] task in every module. */
const val CHECK_RUNS_INTEGRATION_TESTS = "checkRunsIntegrationTests"

/**
 * Every task path `check` reaches inside its own module. The walk does not leave the module (a
 * task of another module belongs to that module's own check) and does not enter a
 * [CheckRunsIntegrationTests], whose inputs are the value being computed. It follows dependsOn
 * edges only (not finalizedBy or mustRunAfter), and it realizes each lazily registered task it
 * reaches; it runs once, when the task graph is built.
 */
fun reachableInModule(check: Task): List<String> {
    val seen = linkedSetOf<String>()
    val pending = ArrayDeque(listOf(check))
    while (pending.isNotEmpty()) {
        val next = pending.removeFirst()
        if (next.project == check.project && next !is CheckRunsIntegrationTests && seen.add(next.path)) {
            pending.addAll(next.taskDependencies.getDependencies(next))
        }
    }
    return seen.toList()
}

/**
 * Fails, naming each one, when a module of the build has no [CheckRunsIntegrationTests] task: a
 * module that does not apply the `easydblab.kotlin-module` convention plugin has no integration tier
 * in its `check`, and nothing else would notice.
 */
abstract class EveryModuleChecksIntegrationTests : DefaultTask() {
    @get:Input
    abstract val modulesWithoutCheck: ListProperty<String>

    @TaskAction
    fun verify() {
        val missing = modulesWithoutCheck.get()
        if (missing.isNotEmpty()) {
            throw GradleException(
                "These modules do not apply easydblab.kotlin-module, so check does not run their " +
                    "integrationTest: ${missing.sorted().joinToString(", ")}",
            )
        }
    }
}

/**
 * The build's modules: this project and every project under it that has a build script. A nested
 * include such as `targets:aws` makes Gradle add the parent `:targets` with no build script; that
 * parent only groups modules, so it holds no code, needs no tiers and is no Kover source.
 */
fun Project.buildModules(): List<Project> = allprojects.filter { it == this || it.buildFile.exists() }

/**
 * Registers root's [EveryModuleChecksIntegrationTests] over every project of the build, and makes
 * this project's `check` run it.
 *
 * The module list is read once, after every module's build script has run, so the answer never
 * depends on the order Gradle configures the modules in, and no task reads another module's tasks
 * while the build runs.
 */
fun Project.registerEveryModuleChecksIntegrationTests(): TaskProvider<EveryModuleChecksIntegrationTests> {
    val task =
        tasks.register<EveryModuleChecksIntegrationTests>("everyModuleChecksIntegrationTests") {
            group = "Verification"
            description = "Fail when a module does not run integrationTest in check"
        }
    gradle.projectsEvaluated {
        val missing =
            buildModules()
                .filter { it.tasks.findByName(CHECK_RUNS_INTEGRATION_TESTS) == null }
                .map { it.path }
        task.configure { modulesWithoutCheck.set(missing) }
    }
    tasks.named("check") { dependsOn(task) }
    return task
}
