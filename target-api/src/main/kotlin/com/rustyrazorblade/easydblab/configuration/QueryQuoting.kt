package com.rustyrazorblade.easydblab.configuration

/**
 * [value] as a double-quoted query string, with `\` and `"` escaped (backslashes first).
 *
 * This is the one quoting rule the query languages this tool writes (LogQL, TraceQL, PromQL)
 * share, so a value from the user cannot end the string early. Every builder of a query quotes
 * through it.
 */
fun quoteLabelValue(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
