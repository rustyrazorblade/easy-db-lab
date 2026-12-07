import org.gradle.api.provider.Property

/**
 * The Kover floor of one module, which every module that applies `easydblab.kotlin-module` must set.
 *
 * Both values have no default, and a module that does not set them fails configuration, so every
 * task of the build fails (even `help`) instead of passing with no floor. The floor is a
 * percentage of covered lines or branches in that module's own classes; the root module's floor
 * applies to its aggregated report.
 */
interface ModuleCoverageExtension {
    /** The minimum covered-line percentage. */
    val lineFloor: Property<Int>

    /** The minimum covered-branch percentage. */
    val branchFloor: Property<Int>
}
