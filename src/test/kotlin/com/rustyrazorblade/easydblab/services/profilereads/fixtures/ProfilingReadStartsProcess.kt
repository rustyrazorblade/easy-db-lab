package com.rustyrazorblade.easydblab.services.profilereads.fixtures

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.ProfilingReadBoundaryTest]:
 * a profile read helper that starts a local process. It sits under `services.profilereads` so both
 * rules select it; the test imports it alone.
 */
class ProfilingReadStartsProcess {
    /** Starts `true`, so the class file holds a real reference to `ProcessBuilder`. */
    fun start(): Process = ProcessBuilder("true").start()
}
