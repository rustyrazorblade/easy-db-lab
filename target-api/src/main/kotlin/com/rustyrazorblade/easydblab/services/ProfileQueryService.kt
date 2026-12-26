package com.rustyrazorblade.easydblab.services

import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.common.TimeWindow
import java.time.Duration

/**
 * Reads the cluster's profile store, in the cluster's tenant, for the `profiling` commands.
 *
 * The port names no backend and no selector language: a read carries structured criteria (or the
 * user's raw selector, passed through untouched), and the answer is in [ProfileKind] and
 * [Profiler] terms, with the backend's own type ID kept beside them. The adapter that speaks the
 * backend's API lives beside the backend, so a target that brings its own profile store implements
 * this interface there.
 */
interface ProfileQueryService {
    /**
     * The distinct sets of service, host, profiler and profile type that sent profiles matching
     * [criteria] over [window], waiting up to [timeout] for the answer. A failure is a
     * [BackendReadException] when the backend answered with an error, did not answer in time, or
     * could not be reached.
     */
    fun series(
        criteria: ProfileCriteria.Filter,
        window: TimeWindow,
        timeout: Duration,
    ): Result<List<ProfileSeries>>
}

/**
 * One distinct label set a profile store holds: who sent profiles, from where, with which profiler,
 * of which type.
 *
 * @property service the service name, or null when the set has none.
 * @property host the host the profiles came from, or null when the set has none.
 * @property profiler the profiler that sent them, or null when the set names none.
 * @property kind the short type the [nativeType] maps to, or null for a type no kind maps.
 * @property nativeType the backend's own profile type ID, mapped to a kind or not.
 */
data class ProfileSeries(
    val service: String?,
    val host: String?,
    val profiler: Profiler?,
    val kind: ProfileKind?,
    val nativeType: String,
)

/**
 * The profiler that sent a profile, as its `profiler` label value. Any stored value is kept as
 * written, so a value from a sender this tool does not know is not lost; [EBPF] and [ASPROF] are the
 * two this tool's senders write.
 */
@JvmInline
value class Profiler(
    val label: String,
) {
    /** The profilers this tool sends with, and the parser of a `--profiler` option. */
    companion object {
        /** The eBPF profiler, which profiles every process on every node. */
        val EBPF = Profiler("ebpf")

        /** async-profiler, through `cassandra profile start` or the Java agent. */
        val ASPROF = Profiler("asprof")

        private val OPTIONS = listOf(ASPROF, EBPF)

        /**
         * The profiler [text] names, in any case.
         *
         * @throws IllegalArgumentException when [text] is not `asprof` or `ebpf`; the message lists both.
         */
        fun parseOption(text: String): Profiler =
            requireNotNull(OPTIONS.find { it.label.equals(text, ignoreCase = true) }) {
                "Unknown profiler '$text'; use one of ${OPTIONS.joinToString(", ") { it.label }}."
            }
    }
}

/** The unit one [ProfileKind]'s values are in, so the values of the type IDs it maps add up. */
enum class ProfileUnit {
    NANOSECONDS,
    BYTES,
}

/**
 * A profile type by the short name the `profiling` commands take with `--type` and print. Each kind
 * is one [unit], so every backend type ID it maps to adds up.
 *
 * @property shortName the name the user types and reads.
 */
enum class ProfileKind(
    val shortName: String,
    val unit: ProfileUnit,
) {
    /** CPU time. */
    CPU("cpu", ProfileUnit.NANOSECONDS),

    /** Bytes allocated, inside and outside TLABs. */
    ALLOC("alloc", ProfileUnit.BYTES),

    /** Time blocked on monitors and on thread park. */
    LOCK("lock", ProfileUnit.NANOSECONDS),

    /** Wall-clock time. */
    WALL("wall", ProfileUnit.NANOSECONDS),
    ;

    /** The parser of a `--type` option. */
    companion object {
        /**
         * The kind whose short name is [text], in any case.
         *
         * @throws IllegalArgumentException when no kind has that name; the message lists every name.
         */
        fun parse(text: String): ProfileKind =
            requireNotNull(entries.find { it.shortName.equals(text, ignoreCase = true) }) {
                "Unknown profile type '$text'; use one of ${entries.joinToString(", ") { it.shortName }}."
            }
    }
}

/** What a profile read matches: structured options, or the user's own selector. */
sealed interface ProfileCriteria {
    /**
     * Profiles of one [cluster], narrowed by every other field that is set: the [service] name, the
     * [host], and [labels] that must equal their values. A selector quotes every value but writes a
     * label name as it is, so every name in [labels] must be a Prometheus label name
     * ([Constants.ProfilingQuery.LABEL_NAME]); any other is refused here, before a selector is built.
     */
    data class Filter(
        val cluster: String,
        val service: String? = null,
        val host: String? = null,
        val labels: Map<String, String> = emptyMap(),
    ) : ProfileCriteria {
        init {
            labels.keys.forEach { name ->
                require(Constants.ProfilingQuery.LABEL_NAME.matches(name)) {
                    "'$name' is not a valid label name: it must match ${Constants.ProfilingQuery.LABEL_NAME.pattern}."
                }
            }
        }
    }

    /**
     * The user's raw selector, sent unchanged in the backend's own language. The tenant still
     * applies; the cluster scope does not: what the user typed is what runs.
     */
    data class Native(
        val selector: String,
    ) : ProfileCriteria
}
