package com.rustyrazorblade.easydblab.commands

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import com.fasterxml.jackson.module.kotlin.registerKotlinModule

/**
 * The Jackson YAML mapper that `hosts`, `cassandra write-config` and `cassandra update-config` read
 * and write YAML with. It is legacy: it stays here, outside `Context`, until those commands move to
 * kaml. That move has to pass the tests that read each output back with an independent parser:
 * `UpdateConfigTest`'s `cassandra_latest.yaml` golden, and the output tests in `WriteConfigTest` and
 * `HostsTest`. New code uses kotlinx.serialization (kaml) instead.
 */
internal object CommandYaml {
    val mapper: ObjectMapper = ObjectMapper(YAMLFactory()).registerKotlinModule()
}
