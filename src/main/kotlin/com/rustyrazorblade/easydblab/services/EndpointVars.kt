package com.rustyrazorblade.easydblab.services

/**
 * The one place that names a kit-ref var: `<prefix>_<family>_<field>`, for example `TARGET_PG_HOST`
 * or `VISIBILITY_OPENSEARCH_URL`.
 *
 * A kit target's endpoints ([KitEndpoint.toVars]) and a reserved target's datastore ([KitRefVars])
 * both build their vars here, so a bench kit reads the same names whichever kind of target it was
 * given, and the two cannot drift apart.
 */
object EndpointVars {
    /** `<prefix>_JDBC_URL`, `_USER` and `_DRIVER`. */
    fun jdbc(
        prefix: String,
        url: String,
        user: String,
        driver: String,
    ): Map<String, String> =
        mapOf(
            "${prefix}_JDBC_URL" to url,
            "${prefix}_JDBC_USER" to user,
            "${prefix}_JDBC_DRIVER" to driver,
        )

    /** `<prefix>_PG_HOST`, `_PORT`, `_USER` and `_DATABASE`. */
    fun pg(
        prefix: String,
        host: String,
        port: Int,
        user: String,
        database: String,
    ): Map<String, String> = hostPortUserDatabase("${prefix}_PG", host, port, user, database)

    /** `<prefix>_MYSQL_HOST`, `_PORT`, `_USER` and `_DATABASE`. */
    fun mysql(
        prefix: String,
        host: String,
        port: Int,
        user: String,
        database: String,
    ): Map<String, String> = hostPortUserDatabase("${prefix}_MYSQL", host, port, user, database)

    /** `<prefix>_NATIVE_HOST`, `_PORT`, `_USER` and `_DATABASE`. */
    fun native(
        prefix: String,
        host: String,
        port: Int,
        user: String,
        database: String,
    ): Map<String, String> = hostPortUserDatabase("${prefix}_NATIVE", host, port, user, database)

    /** `<prefix>_HTTP_URL`. */
    fun http(
        prefix: String,
        url: String,
    ): Map<String, String> = mapOf("${prefix}_HTTP_URL" to url)

    /** `<prefix>_KAFKA_BOOTSTRAP`. */
    fun kafka(
        prefix: String,
        bootstrap: String,
    ): Map<String, String> = mapOf("${prefix}_KAFKA_BOOTSTRAP" to bootstrap)

    /**
     * `<prefix>_CQL_HOSTS` (every host, sorted, comma-separated), `<prefix>_CQL_PORT`, and
     * `<prefix>_CQL_DATACENTER` when [datacenter] is not blank. Sorting makes the value the same
     * whatever order the nodes were found in.
     */
    fun cql(
        prefix: String,
        hosts: List<String>,
        port: Int,
        datacenter: String,
    ): Map<String, String> =
        buildMap {
            put("${prefix}_CQL_HOSTS", hosts.sorted().joinToString(","))
            put("${prefix}_CQL_PORT", port.toString())
            if (datacenter.isNotBlank()) put("${prefix}_CQL_DATACENTER", datacenter)
        }

    /**
     * `<prefix>_OPENSEARCH_URL`, `_SIGNING` and `_REGION`. [signing] is an opaque token the provider
     * defines (`aws-sigv4` on AWS); empty means no request signing, and then [region] is empty too.
     */
    fun openSearch(
        prefix: String,
        url: String,
        signing: String,
        region: String,
    ): Map<String, String> =
        mapOf(
            "${prefix}_OPENSEARCH_URL" to url,
            "${prefix}_OPENSEARCH_SIGNING" to signing,
            "${prefix}_OPENSEARCH_REGION" to region,
        )

    private fun hostPortUserDatabase(
        stem: String,
        host: String,
        port: Int,
        user: String,
        database: String,
    ): Map<String, String> =
        mapOf(
            "${stem}_HOST" to host,
            "${stem}_PORT" to port.toString(),
            "${stem}_USER" to user,
            "${stem}_DATABASE" to database,
        )
}
