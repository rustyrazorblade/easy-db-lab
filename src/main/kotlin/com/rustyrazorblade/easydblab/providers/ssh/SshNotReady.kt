package com.rustyrazorblade.easydblab.providers.ssh

import io.github.oshai.kotlinlogging.KotlinLogging
import org.apache.sshd.common.SshException

private val log = KotlinLogging.logger {}

/**
 * Whether [throwable] is a node whose SSH is not up yet and may answer if asked again: MINA's
 * [SshException] (refused, timed out, key exchange or auth while booting), or a transport that
 * is not ready yet ([SshNotReadyException], such as the `ssm` agent that has not registered). Every
 * other failure will not clear by waiting. Each node's SSH step in `up` uses it to tell a booting
 * node from a broken one.
 */
fun isSshNotReady(throwable: Throwable): Boolean =
    when (throwable) {
        is SshNotReadyException -> {
            log.debug { "SSH transport not ready - will retry: ${throwable.message}" }
            true
        }
        is SshException -> {
            log.debug { "SSH not ready - will retry: ${throwable.message}" }
            true
        }
        else -> false
    }
