package com.rustyrazorblade.easydblab.providers.aws

import com.rustyrazorblade.easydblab.common.AwsConstants
import com.rustyrazorblade.easydblab.common.Constants
import com.rustyrazorblade.easydblab.kernel.ErrorDescription
import com.rustyrazorblade.easydblab.kernel.ProviderErrorHandler
import com.rustyrazorblade.easydblab.kernel.ProviderErrorKind
import com.rustyrazorblade.easydblab.kernel.ProviderResponse
import software.amazon.awssdk.awscore.exception.AwsServiceException
import software.amazon.awssdk.core.exception.SdkClientException
import software.amazon.awssdk.services.ec2.model.Ec2Exception
import software.amazon.awssdk.services.emr.model.EmrException
import software.amazon.awssdk.services.iam.model.IamException
import software.amazon.awssdk.services.opensearch.model.OpenSearchException
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.servicequotas.model.ServiceQuotasException
import software.amazon.awssdk.services.ssm.model.SsmException
import software.amazon.awssdk.services.sso.auth.ExpiredTokenException
import software.amazon.awssdk.services.sts.model.StsException

/**
 * Tells the command layer which AWS failures are a credentials or a permissions problem, and what
 * the user should do about each.
 *
 * It claims an exception by its type and error code alone and takes no dependencies, so it works
 * before a profile exists (`init`, `profile setup`). The error code is checked before the HTTP
 * status, because STS, IAM and S3 answer 403 for bad credentials. Anything else, including a
 * network `SdkClientException`, returns null and is reported as an ordinary execution error.
 */
class AwsErrorHandler : ProviderErrorHandler {
    override fun describe(error: Throwable): ErrorDescription? =
        when (error) {
            is AwsServiceException -> describeService(error)
            is SdkClientException -> describeClient(error)
            else -> null
        }

    private fun describeService(error: AwsServiceException): ErrorDescription? {
        val code = error.awsErrorDetails()?.errorCode()
        val detail = error.awsErrorDetails()?.errorMessage() ?: error.message.orEmpty()
        val kind =
            when {
                code in AwsConstants.AWS.ErrorCodes.CREDENTIALS -> ProviderErrorKind.CREDENTIALS
                code in AwsConstants.AWS.ErrorCodes.PERMISSION_DENIED -> ProviderErrorKind.PERMISSION_DENIED
                // Deliberate null: clock skew is neither credentials nor permission, and it answers 403, so this branch
                // must stay ahead of the 403 fallback below or it would be reported as permission denied.
                code == AwsConstants.AWS.ErrorCodes.CLOCK_SKEW -> null
                error.statusCode() == Constants.HttpStatus.FORBIDDEN -> ProviderErrorKind.PERMISSION_DENIED
                else -> null
            } ?: return null
        val remedy = if (kind == ProviderErrorKind.CREDENTIALS) CREDENTIALS_REMEDY else permissionRemedy(error)
        return ErrorDescription(
            provider = PROVIDER,
            kind = kind,
            detail = detail,
            remedy = remedy,
            response = responseOf(error, code),
        )
    }

    /** The service, error code, HTTP status and request id of [error], which its detail message leaves out. */
    private fun responseOf(
        error: AwsServiceException,
        code: String?,
    ): ProviderResponse =
        ProviderResponse(
            service = error.awsErrorDetails()?.serviceName(),
            errorCode = code,
            statusCode = error.statusCode().takeIf { it > 0 },
            requestId = error.requestId(),
        )

    private fun describeClient(error: SdkClientException): ErrorDescription? {
        val message = error.message.orEmpty()
        val isCredentialsProblem = error is ExpiredTokenException || isProviderCredentialsFailure(error, message)
        return if (isCredentialsProblem) {
            ErrorDescription(provider = PROVIDER, kind = ProviderErrorKind.CREDENTIALS, detail = message, remedy = CREDENTIALS_REMEDY)
        } else {
            null
        }
    }

    /**
     * A missing credentials chain, or an expired or missing SSO token, is a plain `SdkClientException`: the SDK
     * gives it no subtype and no code, so its message alone cannot tell it from an S3 or network error that quotes
     * the same words. What the SDK does fix is where it is raised: a credentials provider
     * (`ProfileCredentialsProvider`, `AwsCredentialsProviderChain`) or an SSO token provider
     * (`SsoOidcTokenProvider` for an `sso_session` profile, `SsoCredentialsProvider`) builds it itself. So it is
     * claimed only when the code that built it, the first frame past the SDK's exception builder, is in one of
     * those packages, and its message starts with one of the SDK's own credentials messages.
     */
    private fun isProviderCredentialsFailure(
        error: SdkClientException,
        message: String,
    ): Boolean {
        val raisedBy =
            error.stackTrace
                .firstOrNull { !it.className.startsWith(AwsConstants.AWS.ErrorCodes.SDK_EXCEPTION_PACKAGE) }
                ?.className
                .orEmpty()
        return AwsConstants.AWS.ErrorCodes.CREDENTIALS_PROVIDER_PACKAGES
            .any { raisedBy.startsWith(it) } &&
            AwsConstants.AWS.ErrorCodes.CREDENTIALS_MESSAGES
                .any { message.startsWith(it) }
    }

    private fun permissionRemedy(error: Throwable): String =
        if (error is StsException) {
            // The only STS call is GetCallerIdentity, which needs no IAM permission, so no lab policy can fix
            // a denial; an organisation-level control is what refuses it.
            STS_REMEDY
        } else {
            policyRemedy(policyFor(error), otherDenials(error))
        }

    private fun policyRemedy(
        policy: String?,
        otherDenials: String,
    ): String =
        if (policy != null) {
            "If this is missing permissions on your AWS user, attach the $policy IAM policy " +
                "(print it with: easy-db-lab show-iam-policies $policy). $otherDenials"
        } else {
            "If this is missing permissions on your AWS user, attach the lab IAM policies " +
                "(${ALL_POLICIES.joinToString(", ")}; print them with: easy-db-lab show-iam-policies). $otherDenials"
        }

    private fun otherDenials(error: Throwable): String = if (error is S3Exception) S3_DENIALS else SERVICE_DENIALS

    private fun policyFor(error: Throwable): String? =
        when (error) {
            is Ec2Exception, is SsmException, is ServiceQuotasException -> AWSPolicy.UserIAM.EC2_POLICY
            is IamException, is S3Exception -> AWSPolicy.UserIAM.IAM_POLICY
            is EmrException -> AWSPolicy.UserIAM.EMR_POLICY
            is OpenSearchException -> AWSPolicy.UserIAM.OPENSEARCH_POLICY
            else -> null
        }

    private companion object {
        const val PROVIDER = "AWS"

        const val STS_REMEDY =
            "STS GetCallerIdentity needs no IAM permission, so no lab policy fixes this. " +
                "A service control policy, permissions boundary or session policy is denying the request."

        const val S3_DENIALS = "A bucket policy, SCP or KMS key policy can also deny the request."

        const val SERVICE_DENIALS = "An SCP or permissions boundary can also deny the request."

        const val CREDENTIALS_REMEDY =
            "Run: easy-db-lab profile setup. " +
                "If you use SSO with the AWS CLI, log in again with: aws sso login " +
                "(add --profile and your profile name if it is not the default), " +
                "and check with: aws sts get-caller-identity"

        val ALL_POLICIES = AWSPolicy.UserIAM.ALL_NAMES
    }
}
