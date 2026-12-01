package com.rustyrazorblade.easydblab.events.fixtures

import com.rustyrazorblade.easydblab.ssh.ISSHClient

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.PackageBoundaryTest]: a class
 * in `events` that depends on the `ssh` adapter package. It sits under `events` so the events layer rule
 * applies to it; the test imports it alone to prove the rule fails on it.
 */
class EventsUseAdapter {
    /** Holds an `ISSHClient` in its signature, so the class file holds a real reference to it. */
    fun client(client: ISSHClient): ISSHClient = client
}
