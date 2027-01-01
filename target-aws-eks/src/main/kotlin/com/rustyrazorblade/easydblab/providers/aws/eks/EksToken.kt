package com.rustyrazorblade.easydblab.providers.aws.eks

import com.rustyrazorblade.easydblab.configuration.eks.EksConstants
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.http.SdkHttpMethod
import software.amazon.awssdk.http.SdkHttpRequest
import software.amazon.awssdk.http.auth.aws.signer.AwsV4FamilyHttpSigner
import software.amazon.awssdk.http.auth.aws.signer.AwsV4HttpSigner
import software.amazon.awssdk.http.auth.spi.signer.HttpSigner
import java.time.Clock
import java.util.Base64

/**
 * Mints the bearer token an EKS cluster's API accepts for the caller's IAM identity, the way
 * `aws-iam-authenticator` and `aws eks get-token` do: a SigV4 presigned STS `GetCallerIdentity`
 * URL with the cluster name in the signed `x-k8s-aws-id` header, base64url without padding and
 * prefixed `k8s-aws-v1.`.
 *
 * It is used only to bootstrap the ServiceAccount the workspace kubeconfig holds; a token lives for
 * [EksConstants.TOKEN_EXPIRY] at most (EKS itself caps it at 15 minutes), so the caller mints a new
 * one whenever it may have expired.
 *
 * @param credentials the profile's credentials
 * @param region the cluster's region; the URL names the regional STS endpoint
 * @param clock the signing time; tests fix it
 */
class EksToken(
    private val credentials: AwsCredentialsProvider,
    private val region: String,
    private val clock: Clock = Clock.systemUTC(),
) {
    /** A fresh token for [clusterName]. */
    fun mint(clusterName: String): String {
        val request =
            SdkHttpRequest
                .builder()
                .method(SdkHttpMethod.GET)
                .protocol("https")
                .host("sts.$region.amazonaws.com")
                .encodedPath("/")
                .putRawQueryParameter("Action", "GetCallerIdentity")
                .putRawQueryParameter("Version", STS_VERSION)
                .putHeader(CLUSTER_HEADER, clusterName)
                .build()
        val signed =
            AwsV4HttpSigner.create().sign { builder ->
                builder
                    .identity(credentials.resolveCredentials())
                    .request(request)
                    .putProperty(AwsV4HttpSigner.REGION_NAME, region)
                    .putProperty(AwsV4HttpSigner.SERVICE_SIGNING_NAME, "sts")
                    .putProperty(AwsV4HttpSigner.AUTH_LOCATION, AwsV4FamilyHttpSigner.AuthLocation.QUERY_STRING)
                    .putProperty(AwsV4HttpSigner.EXPIRATION_DURATION, EksConstants.TOKEN_EXPIRY)
                    .putProperty(HttpSigner.SIGNING_CLOCK, clock)
            }
        val url = signed.request().uri.toString()
        return TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(url.toByteArray(Charsets.UTF_8))
    }

    companion object {
        /** The prefix EKS's authenticator reads a presigned URL token by. */
        const val TOKEN_PREFIX = "k8s-aws-v1."

        /** The signed header that binds a token to one cluster. */
        const val CLUSTER_HEADER = "x-k8s-aws-id"

        private const val STS_VERSION = "2011-06-15"
    }
}
