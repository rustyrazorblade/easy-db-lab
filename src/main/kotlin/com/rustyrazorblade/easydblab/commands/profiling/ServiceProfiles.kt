package com.rustyrazorblade.easydblab.commands.profiling

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.services.ProfileKind
import com.rustyrazorblade.easydblab.services.ProfileSeries
import com.rustyrazorblade.easydblab.services.Profiler

/**
 * One row of `profiling services`: every label set one service sent, folded together. The text and
 * the JSON both print from it, so they never disagree on order.
 *
 * @property service the `service_name` value as stored, or null for sets with none.
 * @property hosts every host, in natural order (`db2` before `db10`).
 * @property profilers `asprof`, `ebpf`, then any other value as written, then
 *   [Constants.ProfilingQuery.UNLABELLED_PROFILER] when a set had no `profiler` label; each once,
 *   so a stored `profiler="unknown"` and an unlabelled set print one `unknown`.
 * @property kinds the short types present, in [ProfileKind] order.
 * @property nativeTypes every backend type ID, mapped to a kind or not, sorted.
 */
data class ServiceProfiles(
    val service: String?,
    val hosts: List<String>,
    val profilers: List<String>,
    val kinds: List<ProfileKind>,
    val nativeTypes: List<String>,
) {
    /** Folds series into rows. */
    companion object {
        private val KNOWN_PROFILERS = listOf(Profiler.ASPROF.label, Profiler.EBPF.label)

        /** One row per service in [series], sorted by name, a set with no service last. */
        fun of(series: List<ProfileSeries>): List<ServiceProfiles> =
            series
                .groupBy { it.service }
                .map { (service, sets) -> row(service, sets) }
                .sortedWith(compareBy(nullsLast()) { it.service })

        private fun row(
            service: String?,
            sets: List<ProfileSeries>,
        ): ServiceProfiles =
            ServiceProfiles(
                service = service,
                hosts = sets.mapNotNull { it.host }.distinct().sortedWith(NaturalOrder),
                profilers = profilers(sets),
                kinds = sets.mapNotNull { it.kind }.distinct().sorted(),
                nativeTypes = sets.map { it.nativeType }.distinct().sorted(),
            )

        private fun profilers(sets: List<ProfileSeries>): List<String> {
            val labels = sets.mapNotNull { it.profiler?.label }.toSet()
            val others = (labels - KNOWN_PROFILERS.toSet()).sorted()
            val unlabelled = if (sets.any { it.profiler == null }) listOf(Constants.ProfilingQuery.UNLABELLED_PROFILER) else emptyList()
            return (KNOWN_PROFILERS.filter { it in labels } + others + unlabelled).distinct()
        }
    }
}
