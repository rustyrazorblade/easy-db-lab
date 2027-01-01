package com.rustyrazorblade.easydblab.services.profilereads.fixtures

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.ProfilingReadBoundaryTest]:
 * a profile read helper that runs a command through `Runtime.exec`. It sits under
 * `services.profilereads` so both rules select it; the test imports it alone.
 */
class ProfilingReadRunsRuntimeExec {
    /** Runs `true`, so the class file holds a real reference to `Runtime`. */
    fun run(): Process = Runtime.getRuntime().exec(arrayOf("true"))
}
