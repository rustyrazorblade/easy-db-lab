package com.rustyrazorblade.easydblab.commands.profiling

/**
 * Which workloads send profiles, printed when `profiling services` finds none, so an empty window
 * says where profiles would have come from rather than leaving the user to guess.
 */
object ProfilingSourcesText {
    /** The sources, one per line. */
    val TEXT: String =
        """
        |Profiles come from:
        |  eBPF (ebpf) profiles every process on every node; a host process is named by its process (cassandra, clickhouse-server).
        |  async-profiler (asprof) sends the database's profiles as cassandra only while `easy-db-lab cassandra profile start` runs on the hosts it names.
        |  Presto and Trino send through the Pyroscope Java agent (asprof).
        |  A managed OpenSearch domain sends no profiles.
        """.trimMargin()
}
