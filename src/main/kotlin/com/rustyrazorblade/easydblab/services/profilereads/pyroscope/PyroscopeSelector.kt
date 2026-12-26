package com.rustyrazorblade.easydblab.services.profilereads.pyroscope

import com.rustyrazorblade.easydblab.services.ProfileCriteria
import com.rustyrazorblade.easydblab.services.PromMatcher
import com.rustyrazorblade.easydblab.services.PromSelector

/**
 * The label selector a profile read sends to Pyroscope. Pyroscope parses it with Prometheus'
 * parser, so a filter is rendered by the shared [PromSelector] and [PromMatcher], which quote every
 * value; an alternation goes through `PromQl.regexAlternation`, which escapes RE2's metacharacters.
 * There is no second renderer and no second escaper.
 *
 * A filter's matchers are in a fixed order: `cluster` first, then `service_name` and `hostname`
 * when set, then the label keys in sorted order, then the extra matchers a read adds. A
 * [ProfileCriteria.Native] selector is sent as the user typed it.
 */
object PyroscopeSelector {
    /** The label every profile of a cluster carries. */
    const val CLUSTER_LABEL = "cluster"

    /** The service a profile belongs to. */
    const val SERVICE_LABEL = "service_name"

    /** The host a profile came from. */
    const val HOST_LABEL = "hostname"

    /** The profiler that sent a profile. */
    const val PROFILER_LABEL = "profiler"

    /** Pyroscope's own label for a profile's type ID. */
    const val TYPE_LABEL = "__profile_type__"

    /** [criteria] as Pyroscope selector text: a filter rendered, a native selector as typed. */
    fun of(criteria: ProfileCriteria): String =
        when (criteria) {
            is ProfileCriteria.Filter -> render(criteria)
            is ProfileCriteria.Native -> criteria.selector
        }

    /** [filter] scoped to its cluster, with [extra] matchers after its own. */
    fun render(
        filter: ProfileCriteria.Filter,
        extra: List<PromMatcher> = emptyList(),
    ): String {
        val matchers =
            listOfNotNull(
                PromMatcher.eq(CLUSTER_LABEL, filter.cluster),
                filter.service?.let { PromMatcher.eq(SERVICE_LABEL, it) },
                filter.host?.let { PromMatcher.eq(HOST_LABEL, it) },
            ) +
                filter.labels.toSortedMap().map { (key, value) -> PromMatcher.eq(key, value) } +
                extra
        return PromSelector("", matchers).render()
    }
}
