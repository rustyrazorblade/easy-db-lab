package com.rustyrazorblade.easydblab.proxy

import com.rustyrazorblade.easydblab.common.Constants

/**
 * The SOCKS5 proxy package's own constants: tunnel ports and timing, the env file keys and the
 * probe budget. Only the `proxy` package uses them.
 *
 * Constants that packages outside `proxy` also use (the port property, the loopback address, the env
 * file names, the network modes, the bind retry and the tunnel-verify attempts) stay in
 * `Constants.Proxy`: `proxy` imports `kernel`, `configuration`, `providers` and `events`, so those
 * packages cannot import it back without a cycle.
 */
object ProxyConstants {
    /**
     * The ports a new SOCKS5 tunnel picks its local port from, at random, with none preferred. The
     * range lies below every OS ephemeral range (Linux 32768-60999, macOS 49152-65535). The OS gives
     * outgoing connections their local port from the ephemeral range, so an outgoing loopback
     * connection could take an ephemeral tunnel port while the tunnel script waits to restart ssh,
     * and the restart would then find its port taken and end the tunnel.
     */
    val LOCAL_PORT_RANGE: IntRange = TUNNEL_PORT_MIN..TUNNEL_PORT_MAX

    /** The first port of [LOCAL_PORT_RANGE]. */
    const val TUNNEL_PORT_MIN = 20000

    /** The last port of [LOCAL_PORT_RANGE]. */
    const val TUNNEL_PORT_MAX = 29999

    /**
     * How many random ports of [LOCAL_PORT_RANGE] a tunnel start tries before it fails. It never
     * falls back to an OS-assigned port, which would be an ephemeral one.
     */
    const val LOCAL_PORT_ATTEMPTS = 20

    /**
     * The env file key an earlier release wrote to say whether the cluster reaches its nodes over
     * Tailscale (`true`/`false`). It is read only from such a file, never written: `true` reads as
     * the `tailscale` network mode and `false` as `socks`, until the next mode write replaces it
     * with [ENV_NETWORK_MODE].
     */
    const val ENV_TAILSCALE_ACTIVE = "EDL_TAILSCALE_ACTIVE"

    /** The env file key that holds the verified tunnel's local port; absent while no tunnel is recorded. */
    const val ENV_SOCKS_PORT = "EDL_SOCKS_PORT"

    /**
     * The env file key that holds the PID of the verified tunnel's `edl-socks-tunnel` script,
     * written and removed with [ENV_SOCKS_PORT]. Shell-side tools use the port only while it is live.
     */
    const val ENV_SOCKS_PID = "EDL_SOCKS_PID"

    /**
     * The env file key that holds the cluster's network mode, `socks`, `tailscale` or `direct`,
     * copied from `networkMode` in `state.json` (the wire ids of `configuration.NetworkMode`). The
     * tool wrappers route through the tunnel only in `socks` mode, and refuse a value they do not know.
     */
    const val ENV_NETWORK_MODE = "EDL_NETWORK_MODE"

    /**
     * Filename of the SOCKS5 tunnel log: the `ssh -v` transcript of every ssh the tunnel script
     * runs and the script's own timestamped lines. It lives under the workspace `logs/` directory
     * (alongside `logs/info.log`). Each launch appends a timestamped header and never truncates
     * it, so it keeps the history of every tunnel. A failed start reads back only its own part,
     * to surface the real ssh error (e.g. a changed host key or refused connection).
     */
    const val SOCKS5_PROXY_LOG_FILE = "socks5-proxy.log"

    /**
     * How many times, [REUSE_VERIFY_DELAY_MS] apart and each bounded by [REUSE_PROBE_ATTEMPT_TIMEOUT_MS],
     * a tunnel whose script still runs (the same PID and script) is probed before it is judged dead and
     * replaced: about 14 s in all. Replacing a working tunnel cuts off every request in flight through
     * it, in every process of the workspace. Under a load of 78, two 1 s probes missed against a working
     * tunnel, and its replacement ended another command's lookup with "Malformed reply from SOCKS server"
     * (issue #1368). A tunnel that is truly dead fails every attempt and is still replaced. One whose
     * process is gone, or whose PID another program now holds, is replaced without a probe.
     */
    const val REUSE_TUNNEL_VERIFY_ATTEMPTS = 5

    /**
     * The budget, in milliseconds, of one probe in the reuse check of a tunnel whose script still runs:
     * twice [PROBE_ATTEMPT_TIMEOUT_MS], so a loaded machine that is slow to schedule the probe or the
     * tunnel's ssh still hears back from a working tunnel. The one lock-free probe keeps the short budget.
     */
    const val REUSE_PROBE_ATTEMPT_TIMEOUT_MS = 2000

    /** How long, in milliseconds, the reuse check of a tunnel whose script still runs waits between two probes. */
    const val REUSE_VERIFY_DELAY_MS = 1000L

    /**
     * The whole budget, in milliseconds, of one end-to-end tunnel probe: the connect, the SOCKS5
     * handshake and CONNECT reply, and the read of the control node's `sshd` banner together. A
     * working tunnel answers in milliseconds; a dead one is given up on after this, every attempt.
     */
    const val PROBE_ATTEMPT_TIMEOUT_MS = 1000

    /**
     * How long after a tunnel last passed the end-to-end probe this process reuses its in-memory
     * tunnel without probing again. Cluster HTTP clients ask for the tunnel on every request, so
     * a burst of requests probes once. Across CLI invocations the state-file path always probes.
     */
    val REUSE_PROBE_FRESHNESS: java.time.Duration = java.time.Duration.ofSeconds(REUSE_PROBE_FRESHNESS_SECONDS)

    /** [REUSE_PROBE_FRESHNESS] in seconds. */
    const val REUSE_PROBE_FRESHNESS_SECONDS = 10L

    /** Seconds `edl-socks-tunnel` waits after its ssh exits before it starts ssh again on the same port. */
    const val TUNNEL_RESTART_BACKOFF_SECONDS = 2

    /** How long, in milliseconds, a fresh tunnel's verify loop waits between two probes. */
    const val TUNNEL_VERIFY_DELAY_MS = 500L

    /** How long, in seconds, a stopped tunnel process is given to end after each signal, TERM and then KILL. */
    const val TUNNEL_STOP_WAIT_SECONDS = 5L

    /** How often, in milliseconds, a stop looks whether a tunnel process this JVM did not start has ended. */
    const val TUNNEL_STOP_POLL_MS = 20L

    private const val MILLIS_PER_SECOND = 1000L

    /** The longest reuse check of a tunnel whose script still runs: every probe to its budget, with the waits between. */
    const val REUSE_CHECK_WORST_MS = REUSE_TUNNEL_VERIFY_ATTEMPTS * (REUSE_PROBE_ATTEMPT_TIMEOUT_MS + REUSE_VERIFY_DELAY_MS)

    /** The longest stop of a superseded tunnel: TERM and KILL to the script, and a KILL to an ssh that outlived it. */
    const val TUNNEL_STOP_WORST_MS = 3 * TUNNEL_STOP_WAIT_SECONDS * MILLIS_PER_SECOND

    /** The longest verify window of one launch: over SSM, every probe to its budget, with the waits between. */
    const val TUNNEL_VERIFY_WORST_MS =
        Constants.Proxy.SSM_TUNNEL_VERIFY_ATTEMPTS * (PROBE_ATTEMPT_TIMEOUT_MS + TUNNEL_VERIFY_DELAY_MS)

    /**
     * The longest a command can hold the tunnel lock for one start: the in-memory and the state-file
     * tunnels each checked and stopped, every port attempt run to the end of its verify window with
     * the pauses between, and the probe after the record.
     */
    const val TUNNEL_START_WORST_MS =
        2 * (REUSE_CHECK_WORST_MS + TUNNEL_STOP_WORST_MS) +
            Constants.Proxy.PORT_BIND_MAX_ATTEMPTS * TUNNEL_VERIFY_WORST_MS +
            (Constants.Proxy.PORT_BIND_MAX_ATTEMPTS - 1) * Constants.Proxy.PORT_BIND_RETRY_INTERVAL_MS +
            REUSE_CHECK_WORST_MS

    /** What [TUNNEL_LOCK_WAIT] adds to [TUNNEL_START_WORST_MS], for a machine slow to schedule the holder. */
    const val TUNNEL_LOCK_WAIT_MARGIN_MS = 30_000L

    /**
     * How long a command waits for another command in the same workspace to finish starting or
     * stopping the tunnel: the slowest start, [TUNNEL_START_WORST_MS], about 5.75 minutes, and a
     * margin, so a waiter never gives up on a start that is still within its bounds.
     */
    val TUNNEL_LOCK_WAIT: java.time.Duration = java.time.Duration.ofMillis(TUNNEL_START_WORST_MS + TUNNEL_LOCK_WAIT_MARGIN_MS)

    /** How often, in milliseconds, a waiting command tries the tunnel lock file again. */
    const val TUNNEL_LOCK_POLL_INTERVAL_MS = 100L
}
