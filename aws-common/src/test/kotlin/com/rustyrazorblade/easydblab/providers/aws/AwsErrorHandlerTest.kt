package com.rustyrazorblade.easydblab.providers.aws

import com.rustyrazorblade.easydblab.common.AwsConstants
import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.EventEnvelope
import com.rustyrazorblade.easydblab.events.EventListener
import com.rustyrazorblade.easydblab.events.toEvent
import com.rustyrazorblade.easydblab.kernel.ProviderErrorKind
import com.rustyrazorblade.easydblab.kernel.ProviderResponse
import com.rustyrazorblade.easydblab.services.CommandFailureReporter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import software.amazon.awssdk.auth.credentials.AwsCredentialsProviderChain
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider
import software.amazon.awssdk.awscore.exception.AwsErrorDetails
import software.amazon.awssdk.awscore.exception.AwsServiceException
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.profiles.ProfileFile
import software.amazon.awssdk.services.ec2.model.Ec2Exception
import software.amazon.awssdk.services.emr.model.EmrException
import software.amazon.awssdk.services.iam.model.IamException
import software.amazon.awssdk.services.opensearch.model.OpenSearchException
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.servicequotas.model.ServiceQuotasException
import software.amazon.awssdk.services.ssm.model.SsmException
import software.amazon.awssdk.services.sts.model.StsException
import java.io.IOException
import java.io.UncheckedIOException

/**
 * Classification of AWS failures, built from real SDK exceptions so an SDK upgrade that rewords a
 * message or renames an error code fails here instead of at a user's terminal.
 */
class AwsErrorHandlerTest {
    private val handler = AwsErrorHandler()

    private fun awsError(
        builder: AwsServiceException.Builder,
        code: String,
        status: Int,
    ): AwsServiceException =
        builder
            .statusCode(status)
            .awsErrorDetails(
                AwsErrorDetails
                    .builder()
                    .errorCode(code)
                    .errorMessage("$code happened")
                    .build(),
            ).message("$code happened")
            .build() as AwsServiceException

    @ParameterizedTest
    @ValueSource(
        strings = [
            "ExpiredToken", "ExpiredTokenException", "RequestExpired", "AuthFailure", "InvalidClientTokenId",
            "UnrecognizedClientException", "InvalidAccessKeyId", "SignatureDoesNotMatch",
            "InvalidSignatureException", "InvalidToken", "TokenRefreshRequired", "MissingAuthenticationToken",
            "IncompleteSignature",
        ],
    )
    fun `credential error codes are credentials even when the status is 403`(code: String) {
        val description = handler.describe(awsError(StsException.builder(), code, 403))

        assertThat(description).isNotNull
        assertThat(description!!.kind).isEqualTo(ProviderErrorKind.CREDENTIALS)
        assertThat(description.provider).isEqualTo("AWS")
        assertThat(description.detail).contains(code)
        assertThat(description.remedy).contains("aws sso login").contains("easy-db-lab profile setup")
    }

    @Test
    fun `the credentials remedy gives profile setup unconditionally and the AWS CLI steps only conditionally`() {
        val remedy = handler.describe(awsError(StsException.builder(), "ExpiredToken", 400))!!.remedy
        val conditional = remedy.indexOf("If you use SSO with the AWS CLI")

        assertThat(remedy).startsWith("Run: easy-db-lab profile setup.")
        assertThat(conditional).isGreaterThan(remedy.indexOf("profile setup"))
        assertThat(remedy.indexOf("aws sso login")).isGreaterThan(conditional)
        assertThat(remedy.indexOf("aws sts get-caller-identity")).isGreaterThan(remedy.indexOf("aws sso login"))
    }

    @Test
    fun `the clock skew code is in neither error code set, and the two sets are disjoint`() {
        val codes = AwsConstants.AWS.ErrorCodes

        assertThat(codes.CREDENTIALS).doesNotContain(codes.CLOCK_SKEW)
        assertThat(codes.PERMISSION_DENIED).doesNotContain(codes.CLOCK_SKEW)
        assertThat(codes.CREDENTIALS).doesNotContainAnyElementsOf(codes.PERMISSION_DENIED)
    }

    @Test
    fun `the credentials remedy never prints a placeholder the user must fill in`() {
        val remedy = handler.describe(awsError(StsException.builder(), "ExpiredToken", 400))!!.remedy

        assertThat(remedy).doesNotContain("<").doesNotContain(">")
    }

    @Test
    fun `an exhausted credentials provider chain is credentials`() {
        val emptyProfile =
            ProfileFile
                .builder()
                .content("[default]\n")
                .type(ProfileFile.Type.CREDENTIALS)
                .build()
        val chain =
            AwsCredentialsProviderChain
                .builder()
                .credentialsProviders(
                    ProfileCredentialsProvider
                        .builder()
                        .profileFile(emptyProfile)
                        .profileName("default")
                        .build(),
                ).build()
        val error = runCatching { chain.resolveCredentials() }.exceptionOrNull()

        assertThat(error!!.message).contains("Unable to load credentials")
        assertThat(handler.describe(error)!!.kind).isEqualTo(ProviderErrorKind.CREDENTIALS)
    }

    @ParameterizedTest
    @ValueSource(strings = ["AccessDenied", "AccessDeniedException", "UnauthorizedOperation"])
    fun `permission error codes are permission denied`(code: String) {
        // AccessDeniedException arrives as a 400 from some services, so the status must not matter.
        val description = handler.describe(awsError(S3Exception.builder(), code, 400))

        assertThat(description!!.kind).isEqualTo(ProviderErrorKind.PERMISSION_DENIED)
    }

    @Test
    fun `any other 403 is permission denied`() {
        val description = handler.describe(awsError(Ec2Exception.builder(), "SomethingNew", 403))

        assertThat(description!!.kind).isEqualTo(ProviderErrorKind.PERMISSION_DENIED)
    }

    @Test
    fun `clock skew 403 is not claimed`() {
        assertThat(handler.describe(awsError(S3Exception.builder(), "RequestTimeTooSkewed", 403))).isNull()
    }

    @Test
    fun `a non 403 service error with an unknown code is not claimed`() {
        assertThat(handler.describe(awsError(Ec2Exception.builder(), "InvalidParameterValue", 400))).isNull()
    }

    private fun realProfileProviderFailure(): Throwable {
        val emptyProfile =
            ProfileFile
                .builder()
                .content("[default]\n")
                .type(ProfileFile.Type.CREDENTIALS)
                .build()
        val provider =
            ProfileCredentialsProvider
                .builder()
                .profileFile(emptyProfile)
                .profileName("default")
                .build()
        return runCatching { provider.resolveCredentials() }.exceptionOrNull()!!
    }

    @Test
    fun `missing credentials from a real profile provider are credentials`() {
        val error = realProfileProviderFailure()

        assertThat(error).isInstanceOf(SdkClientException::class.java)
        assertThat(handler.describe(error)!!.kind).isEqualTo(ProviderErrorKind.CREDENTIALS)
    }

    @Test
    fun `an expired SSO session is credentials, recognised by the SDK's own exception type`() {
        // The message is deliberately unrelated to the old substring: the type alone must decide.
        val error =
            software.amazon.awssdk.services.sso.auth.ExpiredTokenException
                .builder()
                .message("token gone")
                .build()

        assertThat(handler.describe(error)!!.kind).isEqualTo(ProviderErrorKind.CREDENTIALS)
    }

    @Test
    fun `an SdkClientException that only mentions credentials mid-sentence is not claimed`() {
        val mentioned =
            SdkClientException
                .builder()
                .message("Unable to execute HTTP request: proxy said 'Unable to load credentials from any of the providers in the chain'")
                .build()
        val wrapper =
            SdkClientException
                .builder()
                .message("Failed to read the bucket")
                .cause(realProfileProviderFailure())
                .build()

        assertThat(handler.describe(mentioned)).isNull()
        // Only the exception's own message counts; the reporter offers the inner cause separately.
        assertThat(handler.describe(wrapper)).isNull()
        assertThat(handler.describe(wrapper.cause!!)!!.kind).isEqualTo(ProviderErrorKind.CREDENTIALS)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "Unable to load credentials from any of the providers in the chain",
            "Profile file contained no credentials for profile 'default'",
            "The SSO session associated with this profile has expired",
        ],
    )
    fun `a wrapped S3 or network SdkClientException that opens with a credentials phrase is not claimed`(message: String) {
        // Built outside any SDK credentials provider, so only its message resembles a credentials failure.
        val error =
            SdkClientException
                .builder()
                .message(message)
                .cause(UncheckedIOException(IOException("Connection reset while reading s3://bucket/key")))
                .build()

        assertThat(handler.describe(error)).isNull()
    }

    @Test
    fun `a network SdkClientException is not claimed`() {
        val error =
            SdkClientException
                .builder()
                .message("Unable to execute HTTP request: Connect timed out")
                .cause(UncheckedIOException(IOException("timeout")))
                .build()

        assertThat(handler.describe(error)).isNull()
    }

    @Test
    fun `a non AWS exception is not claimed`() {
        assertThat(handler.describe(IllegalStateException("boom"))).isNull()
    }

    @Test
    fun `the remedy names the policy that grants the failing service`() {
        val cases =
            listOf(
                Ec2Exception.builder() to "EasyDBLabEC2",
                ServiceQuotasException.builder() to "EasyDBLabEC2",
                SsmException.builder() to "EasyDBLabEC2",
                IamException.builder() to "EasyDBLabIAM",
                S3Exception.builder() to "EasyDBLabIAM",
                EmrException.builder() to "EasyDBLabEMR",
                OpenSearchException.builder() to "EasyDBLabOpenSearch",
            )
        for ((builder, policy) in cases) {
            val description = handler.describe(awsError(builder, "AccessDenied", 403))!!
            assertThat(description.remedy)
                .describedAs(builder.javaClass.name)
                .contains("show-iam-policies $policy")
        }
    }

    @Test
    fun `the policy named for an S3 failure really holds the S3 actions`() {
        val named = handler.describe(awsError(S3Exception.builder(), "AccessDenied", 403))!!.remedy
        val policies =
            com.rustyrazorblade.easydblab.providers.aws.AWSPolicy.UserIAM
                .loadAll("123456789012")
                .associate { it.name to it.body }

        val s3Holder = policies.filterValues { "\"s3:PutObject\"" in it || "\"s3:GetObject\"" in it }.keys

        assertThat(s3Holder).hasSize(1)
        assertThat(named).contains("show-iam-policies ${s3Holder.single()}")
    }

    @Test
    fun `the policy named for Service Quotas and SSM failures really holds those actions`() {
        val policies =
            com.rustyrazorblade.easydblab.providers.aws.AWSPolicy.UserIAM
                .loadAll("123456789012")
                .associate { it.name to it.body }
        val quotaHolders = policies.filterValues { "\"servicequotas:GetServiceQuota\"" in it }.keys
        val ssmHolders = policies.filterValues { "\"ssm:StartSession\"" in it }.keys

        assertThat(quotaHolders).hasSize(1)
        assertThat(ssmHolders).isEqualTo(quotaHolders)
        for (builder in listOf(ServiceQuotasException.builder(), SsmException.builder())) {
            val remedy = handler.describe(awsError(builder, "AccessDenied", 403))!!.remedy
            assertThat(remedy).contains("show-iam-policies ${quotaHolders.single()}")
        }
    }

    @Test
    fun `the permission remedy does not assert the cause, since a 403 can be a bucket policy, an SCP or a KMS denial`() {
        val remedy = handler.describe(awsError(S3Exception.builder(), "AccessDenied", 403))!!.remedy

        assertThat(remedy)
            .startsWith("If this is missing permissions on your AWS user")
            .contains("attach the EasyDBLabIAM IAM policy")
            .contains("easy-db-lab show-iam-policies EasyDBLabIAM")
            .contains("bucket policy, SCP or KMS key policy can also deny the request")
    }

    @Test
    fun `a non S3 denial mentions an SCP or permissions boundary and no bucket policy`() {
        for (builder in listOf(Ec2Exception.builder(), EmrException.builder(), IamException.builder())) {
            val remedy = handler.describe(awsError(builder, "AccessDenied", 403))!!.remedy

            assertThat(remedy)
                .describedAs(builder.javaClass.name)
                .contains("An SCP or permissions boundary can also deny the request.")
                .doesNotContain("bucket policy")
                .doesNotContain("KMS")
        }
    }

    @Test
    fun `an STS denial names no lab policy, since GetCallerIdentity needs no permission`() {
        val description = handler.describe(awsError(StsException.builder(), "AccessDenied", 403))!!

        assertThat(description.kind).isEqualTo(ProviderErrorKind.PERMISSION_DENIED)
        assertThat(description.remedy)
            .doesNotContain("show-iam-policies")
            .doesNotContain("EasyDBLabEC2")
            .contains("service control policy")
            .contains("permissions boundary")
    }

    @Test
    fun `a denial from a service no lab policy is mapped to names every lab policy`() {
        val description = handler.describe(awsError(AwsServiceException.builder(), "AccessDenied", 403))!!

        assertThat(description.kind).isEqualTo(ProviderErrorKind.PERMISSION_DENIED)
        assertThat(description.remedy).contains("show-iam-policies)")
        AWSPolicy.UserIAM.ALL_NAMES.forEach { assertThat(description.remedy).contains(it) }
    }

    @Test
    fun `a 403 with no error details is permission denied, with the SDK message as its detail`() {
        val error =
            S3Exception
                .builder()
                .statusCode(403)
                .message("Forbidden")
                .build() as AwsServiceException

        val description = handler.describe(error)!!

        assertThat(error.awsErrorDetails()).isNull()
        assertThat(description.kind).isEqualTo(ProviderErrorKind.PERMISSION_DENIED)
        assertThat(description.detail).isEqualTo("Forbidden")
        val response = description.response!!
        assertThat(response.errorCode).isNull()
        assertThat(response.statusCode).isEqualTo(403)
    }

    @Test
    fun `the service, error code, status and request id of the answer are kept and shown`() {
        val error =
            StsException
                .builder()
                .statusCode(403)
                .requestId("req-123")
                .awsErrorDetails(
                    AwsErrorDetails
                        .builder()
                        .serviceName("Sts")
                        .errorCode("ExpiredToken")
                        .errorMessage("The security token included in the request is expired")
                        .build(),
                ).build() as AwsServiceException

        val description = handler.describe(error)!!

        assertThat(description.response)
            .isEqualTo(ProviderResponse(service = "Sts", errorCode = "ExpiredToken", statusCode = 403, requestId = "req-123"))
        assertThat(description.toEvent().toDisplayString())
            .contains("The security token included in the request is expired")
            .contains("(service Sts, code ExpiredToken, HTTP 403, request id req-123)")
    }

    @Test
    fun `a real credentials provider failure wrapped in an unclaimed client exception is reported once, from the inner cause`() {
        val inner = realProfileProviderFailure()
        val outer =
            SdkClientException
                .builder()
                .message("Unable to load credentials while reading s3://bucket/key")
                .cause(inner)
                .build()
        val emitted = mutableListOf<Event>()
        val bus =
            EventBus().also {
                it.addListener(
                    object : EventListener {
                        override fun onEvent(envelope: EventEnvelope) {
                            emitted.add(envelope.event)
                        }

                        override fun close() = Unit
                    },
                )
            }

        CommandFailureReporter(bus, listOf(handler)).report(outer)

        assertThat(handler.describe(outer)).isNull()
        val event = emitted.single() as Event.Command.ProviderError
        assertThat(event.provider).isEqualTo("AWS")
        assertThat(event.kind).isEqualTo(ProviderErrorKind.CREDENTIALS)
        assertThat(event.detail).isEqualTo(inner.message).startsWith("Profile file contained no credentials")
        assertThat(event.remedy).startsWith("Run: easy-db-lab profile setup.")
    }
}
