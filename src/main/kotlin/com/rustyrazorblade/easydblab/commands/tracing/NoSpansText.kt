package com.rustyrazorblade.easydblab.commands.tracing

/**
 * The text `tracing services` and the empty-search hint print when no service sent spans in the
 * window, so a user who sees no services learns which workloads send any.
 */
object NoSpansText {
    /** The text, as two lines. */
    val TEXT: String =
        """
        |No service sent spans in this window.
        |Cassandra and a managed OpenSearch domain send none today. Spans come from the stress job's driver and from kits that send OTLP.
        """.trimMargin()
}
