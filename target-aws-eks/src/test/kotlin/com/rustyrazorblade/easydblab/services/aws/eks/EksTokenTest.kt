package com.rustyrazorblade.easydblab.services.aws.eks

import com.rustyrazorblade.easydblab.providers.aws.eks.EksToken
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import java.net.URI
import java.net.URLDecoder
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64

/**
 * The EKS bearer token is the presigned STS URL the cluster's authenticator accepts: the regional
 * STS host, `GetCallerIdentity`, the cluster name signed in `x-k8s-aws-id`, a 60-second expiry, and
 * a SigV4 signature pinned for fixed credentials and a fixed clock, so a change to what is signed
 * changes the signature.
 */
class EksTokenTest {
    private companion object {
        const val ACCESS_KEY = "AKIDEXAMPLE"
        const val SECRET_KEY = "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY"
        const val SIGNATURE = "a53315e5b5b4bb54c29d32b3dcd0619487e455d104b30b5e4d92eb5fcadfc552"
        val SIGNED_AT: Instant = Instant.parse("2026-01-02T03:04:05Z")
    }

    private fun mint(): String =
        EksToken(
            StaticCredentialsProvider.create(AwsBasicCredentials.create(ACCESS_KEY, SECRET_KEY)),
            EksRig.REGION,
            Clock.fixed(SIGNED_AT, ZoneOffset.UTC),
        ).mint("demo")

    @Test
    fun `the token is the presigned GetCallerIdentity URL bound to the cluster`() {
        val token = mint()
        val url = URI(String(Base64.getUrlDecoder().decode(token.removePrefix(EksToken.TOKEN_PREFIX)), Charsets.UTF_8))
        val query =
            url.rawQuery.split("&").associate { pair ->
                val (key, value) = pair.split("=", limit = 2)
                key to URLDecoder.decode(value, Charsets.UTF_8)
            }

        assertThat(token).startsWith(EksToken.TOKEN_PREFIX).doesNotEndWith("=")
        assertThat(url.scheme).isEqualTo("https")
        assertThat(url.host).isEqualTo("sts.us-west-2.amazonaws.com")
        assertThat(query).isEqualTo(
            mapOf(
                "Action" to "GetCallerIdentity",
                "Version" to "2011-06-15",
                "X-Amz-Algorithm" to "AWS4-HMAC-SHA256",
                "X-Amz-Date" to "20260102T030405Z",
                "X-Amz-SignedHeaders" to "host;x-k8s-aws-id",
                "X-Amz-Credential" to "$ACCESS_KEY/20260102/us-west-2/sts/aws4_request",
                "X-Amz-Expires" to "60",
                "X-Amz-Signature" to SIGNATURE,
            ),
        )
    }
}
