package com.rustyrazorblade.easydblab.profiling

import com.rustyrazorblade.easydblab.common.Constants

/**
 * Runtime async-profiler control for Cassandra nodes.
 *
 * Capture is driven by a node-resident reconciler (`edl-profiling-reconcile`, run by a systemd
 * timer) which attaches async-profiler to the live Cassandra JVM, ships completed JFR chunks to
 * Pyroscope, and prunes the profile directory. The CLI only writes DESIRED_STATE_PATH; the
 * reconciler owns everything else.
 *
 * These constants live here, with the profiling package that owns the desired-state file and its
 * bounds, not in the root `Constants`. The profiler commands and services import this object.
 */
object ProfilingConstants {
    /** Where completed and in-flight JFR chunks live. Deliberately NOT the 777 artifacts dir. */
    const val PROFILE_DIR = "/mnt/db1/cassandra/profiles"

    /** Directory holding DESIRED_STATE_PATH; created by the CLI before the first write. */
    const val DESIRED_STATE_DIR = Constants.Cassandra.NODE_CONFIG_DIR

    /** Desired state, written atomically by the CLI and read by the reconciler. */
    const val DESIRED_STATE_PATH = "$DESIRED_STATE_DIR/profiling.json"

    /** Effective state, rewritten by the reconciler at the end of every pass. */
    const val EFFECTIVE_STATE_PATH = "$PROFILE_DIR/effective-state.json"

    const val JFRCONV_BIN = "/usr/local/async-profiler/bin/jfrconv"

    /** Systemd timer driving the reconciler. */
    const val TIMER_UNIT = "edl-profiling-reconcile.timer"

    /** How often that timer fires. Mirrors `OnUnitActiveSec` in `edl-profiling-reconcile.timer`. */
    const val RECONCILE_INTERVAL_SECONDS = 60L

    /**
     * Age past which a node's effective-state document stops describing the present.
     *
     * The document is rewritten every pass, so with a healthy timer it is never more than one
     * interval old. Five intervals is also `TimeoutStartSec` on the reconcile unit, so a pass
     * being killed at that timeout is the shortest real fault this threshold can see — anything
     * older means the timer is masked, disabled, or the unit is wedged.
     */
    const val STALE_AFTER_SECONDS = 5 * RECONCILE_INTERVAL_SECONDS

    /**
     * JFR rotation interval handed to `asprof --loop`.
     *
     * Each rotation is one Pyroscope upload. On a test cluster, Pyroscope rejected 60-second
     * chunks of the seeded CPU, allocation and lock events, so no profile reached it; 15-second
     * chunks are accepted. Mirrors `FALLBACK_LOOP_INTERVAL` in `edl-profiling-reconcile`.
     */
    const val DEFAULT_LOOP_INTERVAL = "15s"

    /** Age bound on shipped chunks, in minutes. Unshipped and rejected chunks are never pruned. */
    const val DEFAULT_RETENTION_MINUTES = 60

    /** Byte ceiling on the profile directory. Generous: if it engages, that is itself a signal. */
    const val DEFAULT_MAX_BYTES = 2L * 1024 * 1024 * 1024

    /**
     * Smallest retention window the node can honour. Zero puts the prune cutoff at the current
     * instant, deleting every chunk as it lands; negative makes the reconciler discard the whole
     * desired-state document without attaching.
     */
    const val MIN_RETENTION_MINUTES = 1

    /**
     * Smallest byte ceiling the node can honour.
     *
     * One MiB rather than one byte, because the byte bound loses data the same way a too-short
     * retention window does and needs the same floor. A JFR chunk carries its own constant pool
     * and runs to hundreds of kilobytes, so any ceiling below this cannot hold a single chunk:
     * every pass prunes what the previous one collected, and profiling can never produce a
     * profile. A one-byte floor accepted exactly that configuration.
     */
    const val MIN_MAX_BYTES = 1L * 1024 * 1024

    /**
     * Margin the node adds to the rotation interval before a chunk counts as complete.
     *
     * Mirrors `GRACE_EXTRA_SECONDS` in `edl-profiling-reconcile`; the two must stay equal. It
     * lives here as well as there because [requireProfilingBounds] uses it to refuse a
     * retention window shorter than the window a chunk needs in order to be shipped at all.
     */
    const val SHIP_GRACE_SECONDS = 10L

    /**
     * The most chunks one reconcile pass uploads.
     *
     * Mirrors `SHIP_MAX_CHUNKS_PER_PASS` in `edl-profiling-reconcile`; the two must stay equal.
     * The cap is what keeps a pass inside the unit's `TimeoutStartSec` of 300 seconds — six
     * uploads at the node's 30-second upload timeout is 180 seconds worst case, leaving room for
     * the metrics export and the directory walk — so it cannot simply be raised to match a
     * faster rotation. [MIN_LOOP_SECONDS] is the other side of that trade.
     */
    const val SHIP_MAX_CHUNKS_PER_PASS = 6L

    /**
     * Fastest rotation the shipper can keep up with.
     *
     * A pass ships at most [SHIP_MAX_CHUNKS_PER_PASS] chunks and runs every
     * [RECONCILE_INTERVAL_SECONDS], while the profiler produces one chunk per rotation. Any
     * interval below this ratio produces more chunks per pass than a pass can drain, so the
     * queue grows forever until the directory reaches its byte bound and the node stops
     * recording. Until then nothing reports a fault: the per-pass truncation warning is
     * indistinguishable from a backlog that is draining normally.
     *
     * Refused at the CLI rather than on the node, for the same reason as [SHIP_GRACE_SECONDS]:
     * the failure is silent until profiling stops, and the CLI is the one place every route
     * passes through.
     */
    const val MIN_LOOP_SECONDS = RECONCILE_INTERVAL_SECONDS / SHIP_MAX_CHUNKS_PER_PASS

    /**
     * Event set seeded at cluster-up, so a fresh cluster profiles with no operator action.
     *
     * CPU, allocation and lock contention together — the same three the Pyroscope Java agent
     * this replaced produced unconditionally, and what `dashboards/profiling.json`'s Memory,
     * Lock and Mutex panels read. Only wall-clock sampling is exclusive of a CPU event; alloc
     * and lock coexist with cpu in one session, so this is a single recording, not a compromise.
     */
    val DEFAULT_ASPROF_ARGS = listOf("-e", "cpu", "--alloc", "512k", "--lock", "10ms")

    /**
     * The event of a wall-clock session. Pyroscope makes CPU out of its running-thread samples, so
     * every async-profiler CPU read excludes `asprof_event="wall"`.
     */
    const val WALL_EVENT = "wall"

    /** async-profiler's default event, which it records only when nothing else is recorded. */
    const val DEFAULT_EVENT = "cpu"

    /**
     * Marks the event in a chunk name, `cassandra-%p-%t-e_<event>.jfr`. Mirrors `CHUNK_EVENT_MARKER`
     * in `edl-profiling-reconcile`, which reads the event back from the name at upload.
     */
    const val CHUNK_EVENT_INFIX = "-e_"

    /** Default number of completed chunks `fetch` and `flamegraph` operate on. */
    const val DEFAULT_LAST_CHUNKS = 5

    /** Local workspace directory downloads land in. */
    const val LOCAL_DOWNLOAD_DIR = "profiles"

    /** Where node-side flame-graph conversions are written; world-writable, never auto-pruned. */
    const val ARTIFACTS_DIR = "/mnt/db1/cassandra/artifacts"

    /** Default flame-graph output format handed to `jfrconv -o`. */
    const val DEFAULT_FLAMEGRAPH_FORMAT = "html"
}
