package com.rustyrazorblade.easydblab.di

import com.rustyrazorblade.easydblab.common.Constants
import java.io.File

/**
 * Resolves the easy-db-lab user directory.
 * Checks EASY_DB_LAB_USER_DIR environment variable first, falls back to ~/.easy-db-lab
 */
fun resolveEasyDbLabUserDir(): File {
    val envPath = System.getenv(Constants.Environment.USER_DIR)
    return if (envPath != null) {
        File(envPath)
    } else {
        File(System.getProperty("user.home"), ".easy-db-lab")
    }
}
