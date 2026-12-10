package com.rustyrazorblade.easydblab.configuration.profile

/**
 * One row that `profile show` prints for a destination: a setting's name and its value as the user
 * may read it.
 *
 * The destination builds its own rows, so the report names no destination type. A row never holds a
 * secret: a credential is shown by its form, such as `access-key`, and never by its value. A blank
 * [value] prints as `(not set)`.
 */
data class ShownSetting(
    val name: String,
    val value: String,
)
