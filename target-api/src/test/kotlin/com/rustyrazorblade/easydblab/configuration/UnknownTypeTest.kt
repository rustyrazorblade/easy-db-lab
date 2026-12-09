package com.rustyrazorblade.easydblab.configuration

import com.rustyrazorblade.easydblab.configuration.profile.Destination
import kotlinx.serialization.SerializationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * A `state.json` whose target names a type this version does not register, such as one a newer
 * release wrote: the load fails naming the field, the type and the types it knows.
 */
class UnknownTypeTest {
    @TempDir
    lateinit var dir: File

    private val file by lazy { File(dir, CLUSTER_STATE) }

    private fun load() = ClusterStateManager(file, fakeStateFormat()).load()

    @Test
    fun `a location type no target registers fails, naming the field, the type, the known types and the file`() {
        file.writeText("""{"name":"x","target":{"profile":"default","location":{"type":"gcp","project":"p"}}}""")

        assertThatThrownBy { load() }
            .isInstanceOf(SerializationException::class.java)
            .hasMessageContaining("cannot read target.location: this version does not know target type 'gcp'. Known types: $FAKE_TYPE")
            .hasMessageContaining(file.absolutePath)
    }

    @Test
    fun `an infrastructure type no target registers fails, naming the field, the type and the known types`() {
        file.writeText(
            """{"name":"x","target":{"profile":"default","location":{"type":"fake"},"infrastructure":{"type":"gcp","network":7}}}""",
        )

        assertThatThrownBy { load() }
            .isInstanceOf(SerializationException::class.java)
            .hasMessageContaining(
                "cannot read target.infrastructure: this version does not know target type 'gcp'. Known types: $FAKE_TYPE",
            )
    }

    @Test
    fun `the sentence lists the known types sorted`() {
        assertThat(UnknownType.sentence("destination", "type 'x'", listOf("k8s", "aws")))
            .isEqualTo("this version does not know destination type 'x'. Known types: aws, k8s")
    }

    @Test
    fun `the known types of a base class are the serial names the module registers for it`() {
        assertThat(UnknownType.knownTypes(fakeStateSerializers, Location::class)).containsExactly(FAKE_TYPE)
        assertThat(UnknownType.knownTypes(fakeStateSerializers, Destination::class)).isEmpty()
    }
}
