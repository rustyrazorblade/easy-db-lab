package com.rustyrazorblade.easydblab.services.aws.eks

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.io.File

/**
 * The principal `up` gives the cluster access entry: an IAM user as STS reports it, and an
 * assumed-role session as its role, with the role's path read from IAM and the session dropped.
 * Each case runs a whole `up`, so the path comes through the real role adapter's `GetRole`.
 */
class EksCallerPrincipalTest {
    @TempDir
    lateinit var dir: File

    companion object {
        private const val ACCOUNT = InMemoryIam.ACCOUNT

        @JvmStatic
        fun callers(): List<Arguments> =
            listOf(
                Arguments.of("arn:aws:iam::$ACCOUNT:user/tester", null, null, "arn:aws:iam::$ACCOUNT:user/tester"),
                Arguments.of(
                    "arn:aws:sts::$ACCOUNT:assumed-role/Builder/session-1",
                    "Builder",
                    "/",
                    "arn:aws:iam::$ACCOUNT:role/Builder",
                ),
                Arguments.of(
                    "arn:aws:sts::$ACCOUNT:assumed-role/AWSReservedSSO_Admin_0123abcd/someone@example.com",
                    "AWSReservedSSO_Admin_0123abcd",
                    "/aws-reserved/sso.amazonaws.com/",
                    "arn:aws:iam::$ACCOUNT:role/aws-reserved/sso.amazonaws.com/AWSReservedSSO_Admin_0123abcd",
                ),
            )
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("callers")
    fun `the access entry names the caller's IAM principal`(
        callerArn: String,
        role: String?,
        path: String?,
        principal: String,
    ) {
        val rig = EksRig(dir)
        role?.let { rig.iam.seedRole(it, checkNotNull(path)) }
        rig.eks.callerArn = callerArn
        rig.eks.bootstrapsCreator = false

        rig.provisioning.provision()

        assertThat(rig.eks.accessEntries).containsExactly(principal)
    }
}
