package com.rustyrazorblade.easydblab.configuration.grafana

import com.rustyrazorblade.easydblab.configuration.grafana.ClusterFilterGuards.Language
import com.rustyrazorblade.easydblab.configuration.grafana.ClusterFilterGuards.Query

/**
 * Finds the profile panel targets and links of a dashboard that can show a wall-clock
 * async-profiler session as CPU.
 *
 * Pyroscope's JFR parser turns the running-thread samples of a wall-only upload into `process_cpu`
 * (issue 1412), so every panel target or link that can return async-profiler CPU must carry
 * `asprof_event!="wall"`. A query can return it when its profile type is `process_cpu:...` or a
 * variable (which may be CPU), and it reads async-profiler: `profiler="asprof"`, or the dashboard's
 * `profiler` variable. Template variables are pickers, not CPU readings, and are never checked:
 * a picker must keep listing a wall-only host so the dashboard's wall panel can show it.
 */
object AsprofWallGuards {
    private val readsAsprof = Regex("""(^|[{,\s])profiler\s*=\s*"(asprof|\$(\{profiler}|profiler\b))"""")
    private val excludesWall = Regex("""(^|[{,\s])asprof_event\s*!=\s*"wall"""")

    /** True when [query] is a panel target or link that can return async-profiler CPU and does not exclude wall uploads. */
    fun missesWallExclusion(query: Query): Boolean = readsAsprofCpu(query) && !excludesWall.containsMatchIn(query.text)

    private fun readsAsprofCpu(query: Query): Boolean =
        !query.isVariable &&
            query.language == Language.PROFILES &&
            mayBeCpu(query.profileType) &&
            readsAsprof.containsMatchIn(query.text)

    /** A query with no profile type of its own, or a variable one, may be CPU. */
    private fun mayBeCpu(profileType: String?): Boolean =
        profileType == null || profileType.startsWith(CPU_TYPE_PREFIX) || '$' in profileType

    private const val CPU_TYPE_PREFIX = "process_cpu:"
}
