package com.rustyrazorblade.easydblab.commands.converters

import com.rustyrazorblade.easydblab.configuration.ServerType
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import picocli.CommandLine.TypeConversionException

class PicoServerTypeConverterTest {
    private val converter = PicoServerTypeConverter()

    @ParameterizedTest
    @ValueSource(strings = ["db", "database", "cassandra"])
    fun `every name of the database node converts to ServerType Database`(name: String) {
        assertThat(converter.convert(name)).isEqualTo(ServerType.Database)
    }

    @Test
    fun `converts stress to ServerType Stress`() {
        val result = converter.convert("stress")
        assertThat(result).isEqualTo(ServerType.Stress)
    }

    @Test
    fun `converts control to ServerType Control`() {
        val result = converter.convert("control")
        assertThat(result).isEqualTo(ServerType.Control)
    }

    @Test
    fun `handles uppercase input`() {
        assertThat(converter.convert("CASSANDRA")).isEqualTo(ServerType.Database)
        assertThat(converter.convert("DB")).isEqualTo(ServerType.Database)
        assertThat(converter.convert("STRESS")).isEqualTo(ServerType.Stress)
        assertThat(converter.convert("CONTROL")).isEqualTo(ServerType.Control)
    }

    @Test
    fun `handles mixed case input`() {
        assertThat(converter.convert("Cassandra")).isEqualTo(ServerType.Database)
        assertThat(converter.convert("CasSanDra")).isEqualTo(ServerType.Database)
        assertThat(converter.convert("Db")).isEqualTo(ServerType.Database)
        assertThat(converter.convert("DataBase")).isEqualTo(ServerType.Database)
    }

    @Test
    fun `trims whitespace from input`() {
        assertThat(converter.convert("  cassandra  ")).isEqualTo(ServerType.Database)
        assertThat(converter.convert(" db ")).isEqualTo(ServerType.Database)
        assertThat(converter.convert("\tstress\t")).isEqualTo(ServerType.Stress)
    }

    @Test
    fun `throws TypeConversionException for invalid server type`() {
        assertThatThrownBy { converter.convert("invalid") }
            .isInstanceOf(TypeConversionException::class.java)
            .hasMessageContaining("Invalid server type: invalid")
            .hasMessageContaining("db, stress, or control")
    }

    @Test
    fun `throws TypeConversionException for empty input`() {
        assertThatThrownBy { converter.convert("") }
            .isInstanceOf(TypeConversionException::class.java)
            .hasMessageContaining("Invalid server type")
    }

    @Test
    fun `throws TypeConversionException for whitespace-only input`() {
        assertThatThrownBy { converter.convert("   ") }
            .isInstanceOf(TypeConversionException::class.java)
            .hasMessageContaining("Invalid server type")
    }
}
