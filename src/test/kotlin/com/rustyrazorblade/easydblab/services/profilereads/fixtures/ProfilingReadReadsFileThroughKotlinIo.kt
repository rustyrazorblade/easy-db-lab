package com.rustyrazorblade.easydblab.services.profilereads.fixtures

import java.io.File

/**
 * A deliberate violation for [com.rustyrazorblade.easydblab.architecture.ProfilingReadBoundaryTest]:
 * a profile read helper that reads a local file (a copied JFR) through Kotlin's `readText`, which
 * compiles to `kotlin.io.FilesKt`. It sits under `services.profilereads` so both rules select it;
 * the test imports it alone.
 */
class ProfilingReadReadsFileThroughKotlinIo {
    /** Reads [file], so the class file holds a real call to `kotlin.io.FilesKt`. */
    fun read(file: File): String = file.readText()
}
