package com.rustyrazorblade.easydblab.services.command

import com.rustyrazorblade.easydblab.annotations.RequiresProxy
import com.rustyrazorblade.easydblab.common.runCatchingException
import com.rustyrazorblade.easydblab.proxy.ProxyPreflight
import io.github.oshai.kotlinlogging.KotlinLogging

/**
 * Starts or reuses the SOCKS5 tunnel before a [RequiresProxy] command (see [ProxyPreflight]).
 *
 * A failure to establish the tunnel propagates and is reported like a failure inside the command:
 * the annotation says the command cannot work without it, so running on without it would only
 * defer the failure to a more confusing Fabric8 or HTTP error. `Down` is never annotated, so it
 * never starts a tunnel it would tear down.
 *
 * The one exception is a command whose annotation sets `tolerateFailure = true` (only `Status`).
 * For it the failure is recorded on [ProxyPreflight.recordFailure] and the command runs; the
 * command reads [ProxyPreflight.failure] and reports a degraded state. It applies only to a command
 * that opted in where it is declared, and only to this one failure.
 */
class ProxyGate(
    private val proxyPreflight: ProxyPreflight,
) : CommandGate {
    override fun applies(annotations: List<Annotation>): Boolean = annotations.any { it is RequiresProxy }

    override fun check(call: GateCall): Int? {
        val requiresProxy = call.annotations.filterIsInstance<RequiresProxy>().first()
        if (requiresProxy.tolerateFailure) {
            // A JVM Error (out of memory) is not a tunnel failure, so it is not tolerated.
            runCatchingException { proxyPreflight.ensureTunnel() }
                .onFailure { e ->
                    log.warn(e) {
                        "Proxy failed to establish for ${call.command::class.simpleName}; " +
                            "this command tolerates the failure and will report degraded state"
                    }
                    proxyPreflight.recordFailure(e)
                }
        } else {
            proxyPreflight.ensureTunnel()
        }
        return null
    }

    companion object {
        private val log = KotlinLogging.logger {}
    }
}
