package com.rustyrazorblade.easydblab.configuration

import kotlinx.serialization.json.Json
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * A [NetworkMode]'s [NetworkMode.id] is both what `state.json` holds and what the proxy env file and
 * the tool wrappers read, so the two must be one value, and the values the shell side knows.
 */
class NetworkModeTest {
    @Test
    fun `each mode is written to state json as its id, and its id reads back as the mode`() {
        NetworkMode.entries.forEach { mode ->
            assertThat(Json.encodeToString(NetworkMode.serializer(), mode)).isEqualTo("\"${mode.id}\"")
            assertThat(NetworkMode.fromId(mode.id)).isEqualTo(mode)
        }
    }

    @Test
    fun `the ids are the values the tool wrappers and env sh test for`() {
        assertThat(NetworkMode.knownIds).isEqualTo("socks, tailscale, direct")
    }
}
