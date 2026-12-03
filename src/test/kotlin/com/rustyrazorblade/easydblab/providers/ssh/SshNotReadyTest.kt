package com.rustyrazorblade.easydblab.providers.ssh

import com.rustyrazorblade.easydblab.providers.aws.ssm.SsmForwardNotReadyException
import org.apache.sshd.common.SshException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.io.IOException
import java.util.stream.Stream

/**
 * [isSshNotReady] is the one question `up` asks of a node's SSH failure: wait, or fail. The table
 * covers each kind of failure the question must separate, including a transport's own subtype of
 * [SshNotReadyException], which stands in for every provider.
 */
class SshNotReadyTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("failures")
    fun `a failure is not ready only when waiting can clear it`(
        name: String,
        failure: Throwable,
        notReady: Boolean,
    ) {
        assertThat(isSshNotReady(failure)).describedAs(name).isEqualTo(notReady)
    }

    companion object {
        @JvmStatic
        fun failures(): Stream<Arguments> =
            Stream.of(
                Arguments.of("the neutral exception", SshNotReadyException("not ready"), true),
                Arguments.of("a transport subtype", SsmForwardNotReadyException("i-0abc", "t", "Not ready."), true),
                Arguments.of("a MINA SSH exception", SshException("refused"), true),
                Arguments.of("another IO failure", IOException("disk"), false),
                Arguments.of("an illegal argument", IllegalArgumentException("bad host"), false),
            )
    }
}
