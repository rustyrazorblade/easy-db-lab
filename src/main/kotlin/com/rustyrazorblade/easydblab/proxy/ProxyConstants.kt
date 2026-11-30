package com.rustyrazorblade.easydblab.proxy

/**
 * The SOCKS5 proxy's constants: tunnel ports, timing, the env file and the network modes.
 *
 * They live here, with the proxy package that owns the tunnel, not in the root `Constants`. Other
 * packages that route through the tunnel import this object.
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
     * JVM system property used to publish the active SOCKS5 proxy port to the clients that need
     * the tunnel (fabric8 K8s, OkHttp). Deliberately NOT the standard `socksProxyHost`/
     * `socksProxyPort`: setting those makes java.net route every socket (including the AWS SDK)
     * through the tunnel. This private name carries only the port, so cluster clients can opt in
     * explicitly while AWS and all other traffic stays direct.
     */
    const val PORT_PROPERTY = "easydblab.socks5Port"

    /**
     * The address the SOCKS5 tunnel listens on, `ssh -D 127.0.0.1:<port>`, and the one every client
     * of the tunnel connects to. It is IPv4 loopback only, never `localhost`: an ssh that also
     * listened on `::1` keeps running with only that address bound when another process holds
     * 127.0.0.1 on the port, and a client of `localhost` could then reach that other process.
     */
    const val TUNNEL_LISTEN_ADDRESS = "127.0.0.1"

    /**
     * The sourceable file in the workspace that holds the proxy state shell-side tools read: the
     * tool wrappers in `bin/`, the tunnel script and `env.sh`. The CLI writes only [ENV_NETWORK_MODE],
     * [ENV_SOCKS_PORT] and [ENV_SOCKS_PID], one `KEY=value` line each, so no shell code ever parses
     * JSON. A file from an earlier release holds [ENV_TAILSCALE_ACTIVE] in place of the mode.
     */
    const val ENV_FILE = ".socks5-proxy.env"

    /**
     * The lock file beside [ENV_FILE]. Every update of the env file holds an exclusive lock on it
     * while it reads, changes and replaces the file, so two CLI processes never lose each other's keys.
     */
    const val ENV_LOCK_FILE = ".socks5-proxy.env.lock"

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
     * The wire id of the direct network mode, for the one place that cannot name
     * `configuration.NetworkMode`: the `Proxy.TunnelNotNeeded` event text.
     */
    const val NETWORK_MODE_DIRECT = "direct"

    /** The wire id of the Tailscale network mode, for the same reason as [NETWORK_MODE_DIRECT]. */
    const val NETWORK_MODE_TAILSCALE = "tailscale"

    /**
     * Filename of the SOCKS5 tunnel log: the `ssh -v` transcript of every ssh the tunnel script
     * runs and the script's own timestamped lines. It lives under the workspace `logs/` directory
     * (alongside `logs/info.log`). Each launch appends a timestamped header and never truncates
     * it, so it keeps the history of every tunnel. A failed start reads back only its own part,
     * to surface the real ssh error (e.g. a changed host key or refused connection).
     */
    const val SOCKS5_PROXY_LOG_FILE = "socks5-proxy.log"

    /**
     * How many times a SOCKS5 proxy start launches `ssh -D`, each on a freshly selected port,
     * when the previous attempt died because its local port was already bound. Two workspaces
     * starting a proxy at the same moment can both find the same port free; the loser's ssh
     * exits with "cannot listen to port" and the next attempt picks another port.
     */
    const val PORT_BIND_MAX_ATTEMPTS = 3

    /** Pause between those attempts, long enough for the winning ssh to hold its port. */
    const val PORT_BIND_RETRY_INTERVAL_MS = 100L

    /**
     * How many times, 500ms apart, a fresh SOCKS tunnel is probed before it counts as failed,
     * when ssh dials the node directly: about 5s, and a direct tunnel is up in well under one.
     */
    const val DIRECT_TUNNEL_VERIFY_ATTEMPTS = 10

    /**
     * The same budget under the `ssm` SSH transport: about 30s. ssh first waits on
     * `aws ssm start-session` (CLI start-up, the StartSession call, the plugin's WebSocket) and
     * then runs key exchange and auth through it, which takes several seconds. The loop returns
     * on the first success and stops the moment ssh dies, so the longer budget costs time only
     * when a live ssh never produces a tunnel.
     */
    const val SSM_TUNNEL_VERIFY_ATTEMPTS = 60

    /**
     * How many times, 500ms apart, a running tunnel is probed before it is reused. A tunnel
     * that is up answers the first probe; a second covers one dropped packet. One that fails
     * both is stopped and replaced.
     */
    const val REUSE_TUNNEL_VERIFY_ATTEMPTS = 2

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
}
