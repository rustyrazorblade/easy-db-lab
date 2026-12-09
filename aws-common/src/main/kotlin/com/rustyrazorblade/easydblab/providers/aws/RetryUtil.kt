package com.rustyrazorblade.easydblab.providers.aws

import com.rustyrazorblade.easydblab.common.AwsConstants
import com.rustyrazorblade.easydblab.common.Constants
import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.resilience4j.retry.RetryConfig
import software.amazon.awssdk.awscore.exception.AwsServiceException
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.services.ec2.model.Ec2Exception
import software.amazon.awssdk.services.iam.model.EntityAlreadyExistsException
import software.amazon.awssdk.services.iam.model.IamException
import software.amazon.awssdk.services.s3.model.S3Exception
import java.time.Duration

/**
 * The AWS retry policies: each one matches AWS SDK exceptions (IAM, EC2, S3, EMR, VPC) and their
 * eventual-consistency cases.
 *
 * Only AWS adapter code (`providers.aws`, `services.aws`) uses it. The policies that name no
 * provider are in `kernel.retry.RetryPolicies`; Docker's are beside its client
 * (`providers.docker.DockerRetry`, `providers.docker.DockerBuildRetry`).
 */
object RetryUtil {
    private val log = KotlinLogging.logger {}

    /**
     * Creates retry configuration for IAM operations.
     *
     * IAM operations require special handling due to AWS eventual consistency:
     * - Higher retry count (5 attempts) to handle propagation delays
     * - Retries on 404 (not found) errors as resources may not be visible immediately
     * - Retries on 5xx server errors
     * - Does NOT retry on 403 (forbidden) as these are permission errors
     * - Does NOT retry on EntityAlreadyExistsException
     *
     * Exponential backoff: 1s, 2s, 4s, 8s, 16s
     *
     * @return RetryConfig configured for IAM operations
     */
    fun createIAMRetryConfig(): RetryConfig =
        RetryConfig
            .custom<Unit>()
            .maxAttempts(Constants.Retry.MAX_INSTANCE_PROFILE_RETRIES)
            .intervalFunction { attemptCount ->
                // Exponential backoff: 1s, 2s, 4s, 8s, 16s
                Constants.Retry.EXPONENTIAL_BACKOFF_BASE_MS * (1L shl (attemptCount - 1))
            }.retryOnException { throwable ->
                when {
                    throwable !is IamException -> false
                    throwable is EntityAlreadyExistsException -> false // Don't retry if already exists
                    throwable.statusCode() == Constants.HttpStatus.FORBIDDEN -> {
                        log.warn { "Permission denied for IAM operation - will not retry" }
                        false
                    }
                    throwable.statusCode() in
                        Constants.HttpStatus.SERVER_ERROR_MIN..Constants.HttpStatus.SERVER_ERROR_MAX -> {
                        log.warn {
                            "AWS service error ${throwable.statusCode()} for IAM operation - will retry"
                        }
                        true
                    }
                    throwable.statusCode() == Constants.HttpStatus.NOT_FOUND -> {
                        log.warn { "Resource not found (eventual consistency) - will retry IAM operation" }
                        true
                    }
                    else -> {
                        log.warn { "IAM error: ${throwable.message} - will retry" }
                        true
                    }
                }
            }.build()

    /**
     * Creates retry configuration for EC2 instance operations.
     *
     * EC2 instance operations require special handling due to AWS eventual consistency:
     * - Higher retry count (5 attempts) to handle propagation delays after instance creation
     * - Retries on InvalidInstanceID.NotFound (instance not yet visible). Matched on the error
     *   code: the message reads "does not exist" for one id and "do not exist" for several
     * - Retries on 5xx server errors
     * - Does NOT retry on other 4xx client errors (e.g., permission errors)
     *
     * Exponential backoff: 1s, 2s, 4s, 8s, 16s
     *
     * @return RetryConfig configured for EC2 instance operations
     */
    fun <T> createEC2InstanceRetryConfig(): RetryConfig =
        RetryConfig
            .custom<T>()
            .maxAttempts(Constants.Retry.MAX_EC2_INSTANCE_RETRIES)
            .intervalFunction { attemptCount ->
                // Exponential backoff: 1s, 2s, 4s, 8s, 16s
                Constants.Retry.EXPONENTIAL_BACKOFF_BASE_MS * (1L shl (attemptCount - 1))
            }.retryOnException { throwable ->
                when {
                    throwable !is AwsServiceException -> false
                    // Instance not visible yet - eventual consistency after instance creation
                    throwable.awsErrorDetails()?.errorCode() == AwsConstants.AWS.EC2_INSTANCE_NOT_FOUND -> {
                        log.warn { "Instance not yet visible (eventual consistency) - will retry" }
                        true
                    }
                    // Retry on server errors
                    throwable.statusCode() in
                        Constants.HttpStatus.SERVER_ERROR_MIN..Constants.HttpStatus.SERVER_ERROR_MAX -> {
                        log.warn { "AWS service error ${throwable.statusCode()} - will retry" }
                        true
                    }
                    else -> false
                }
            }.build()

    /**
     * Creates retry configuration for the EC2 calls `up` makes per batch of new instances
     * (RunInstances, CreateTags) at 1,000-node scale.
     *
     * - Retries `RequestLimitExceeded`: EC2 throttles a burst of launch and tag calls, and a
     *   1,000-node `up` makes hundreds. The SDK's own few retries are not enough for that
     * - Retries `InvalidInstanceID.NotFound`: a tag on an instance RunInstances just returned can
     *   fail until EC2 sees it
     * - Retries 5xx server errors
     * - Nothing else: a capacity, quota or permission error does not clear by waiting
     *
     * A retried RunInstances is safe only because its request carries a client token: EC2
     * answers a repeat with the instances the first call launched instead of launching more.
     *
     * Exponential backoff from [backoffBase], capped at [Constants.Scale.THROTTLE_BACKOFF_MAX_MS],
     * up to [Constants.Scale.THROTTLE_MAX_ATTEMPTS] attempts
     *
     * @param backoffBase the first wait; tests pass a short one
     * @return RetryConfig for EC2 calls that AWS throttles at scale
     */
    fun <T> createEc2ThrottleRetryConfig(
        backoffBase: Duration = Duration.ofMillis(Constants.Scale.THROTTLE_BACKOFF_BASE_MS),
    ): RetryConfig =
        RetryConfig
            .custom<T>()
            .maxAttempts(Constants.Scale.THROTTLE_MAX_ATTEMPTS)
            .intervalFunction { attemptCount ->
                minOf(backoffBase.toMillis() * (1L shl (attemptCount - 1)), Constants.Scale.THROTTLE_BACKOFF_MAX_MS)
            }.retryOnException { throwable ->
                val code = (throwable as? AwsServiceException)?.awsErrorDetails()?.errorCode()
                when {
                    throwable !is AwsServiceException -> false
                    // AWS sends this as a 500, but waiting does not create capacity: fail fast.
                    code == AwsConstants.AWS.EC2_INSUFFICIENT_CAPACITY -> false
                    code == EC2_THROTTLED || code == AwsConstants.AWS.EC2_INSTANCE_NOT_FOUND -> {
                        log.warn { "EC2 $code - will retry" }
                        true
                    }
                    throwable.statusCode() >= Constants.HttpStatus.SERVER_ERROR_MIN -> {
                        log.warn { "AWS service error ${throwable.statusCode()} - will retry" }
                        true
                    }
                    else -> false
                }
            }.build()

    /** EC2's error code for a throttled request. */
    private const val EC2_THROTTLED = "RequestLimitExceeded"

    /**
     * Creates retry configuration for standard AWS operations (S3, EC2, EMR, etc.).
     *
     * Standard AWS operations:
     * - Standard retry count (3 attempts)
     * - Retries only on 5xx server errors
     * - Does NOT retry on 4xx client errors
     *
     * Note: For IAM operations, use createIAMRetryConfig() instead, which has
     * special handling for eventual consistency (404 errors) and higher retry count.
     * For EC2 instance operations (describeInstances after create), use
     * createEC2InstanceRetryConfig() instead.
     *
     * Exponential backoff: 1s, 2s, 4s
     *
     * @return RetryConfig configured for standard AWS operations
     */
    fun <T> createAwsRetryConfig(): RetryConfig =
        RetryConfig
            .custom<T>()
            .maxAttempts(Constants.Retry.MAX_AWS_RETRIES)
            .intervalFunction { attemptCount ->
                // Exponential backoff: 1s, 2s, 4s
                Constants.Retry.EXPONENTIAL_BACKOFF_BASE_MS * (1L shl (attemptCount - 1))
            }.retryOnException { throwable ->
                // Retry on AWS service errors (5xx), but not on client errors (4xx)
                throwable is AwsServiceException &&
                    throwable.statusCode() >= Constants.HttpStatus.CLIENT_ERROR_THRESHOLD
            }.build()

    /**
     * Creates retry configuration for creating a VPC on an auto-selected CIDR.
     *
     * Each attempt picks a new random unused block, excluding the ones already tried, so there is
     * nothing to wait for between attempts; transient AWS errors are already retried with backoff
     * inside `createVpc`. Only AWS failures ([SdkException]) are retried — running out of free
     * blocks is final.
     *
     * No wait, up to [Constants.Vpc.CIDR_AUTO_SELECT_MAX_ATTEMPTS] attempts
     *
     * @return RetryConfig configured for VPC creation on an auto-selected CIDR
     */
    fun createVpcAutoCidrRetryConfig(): RetryConfig =
        RetryConfig
            .custom<Any>()
            .maxAttempts(Constants.Vpc.CIDR_AUTO_SELECT_MAX_ATTEMPTS)
            .waitDuration(Duration.ZERO)
            .retryExceptions(SdkException::class.java)
            .build()

    /**
     * Creates retry configuration for S3 log retrieval with eventual consistency.
     *
     * EMR logs may not be immediately available after job completion:
     * - Retries on NoSuchKeyException (404) since logs may not be uploaded yet
     * - Retries on 5xx server errors
     * - Fixed delay (not exponential) since we're waiting for external upload
     *
     * Fixed interval: 3 seconds between attempts, up to 10 attempts (~30s total wait)
     *
     * @return RetryConfig configured for S3 log retrieval operations
     */
    fun <T> createS3LogRetrievalRetryConfig(): RetryConfig =
        RetryConfig
            .custom<T>()
            .maxAttempts(Constants.Retry.MAX_LOG_RETRIEVAL_RETRIES)
            .intervalFunction { _ ->
                // Fixed delay since we're waiting for external upload
                Constants.Retry.LOG_RETRIEVAL_RETRY_DELAY_MS
            }.retryOnException { throwable ->
                when {
                    throwable is S3Exception && throwable.statusCode() == Constants.HttpStatus.NOT_FOUND -> {
                        log.debug { "Log file not yet available in S3 (404) - will retry" }
                        true
                    }
                    throwable is S3Exception && throwable.statusCode() >= Constants.HttpStatus.SERVER_ERROR_MIN -> {
                        log.warn { "S3 server error ${throwable.statusCode()} - will retry" }
                        true
                    }
                    else -> false
                }
            }.build()

    /**
     * Creates retry configuration for VPC teardown deletion operations.
     *
     * During VPC teardown, resources may have lingering dependencies (e.g., ENIs
     * still detaching after OpenSearch/NAT gateway deletion). AWS returns
     * DependencyViolation (400) errors for these transient states.
     *
     * - 5 attempts with longer exponential backoff (5s, 10s, 20s, 40s)
     * - Retries on Ec2Exception with error code "DependencyViolation"
     * - Retries on 5xx server errors
     * - Does NOT retry on other 4xx client errors
     *
     * @return RetryConfig configured for VPC teardown deletion operations
     */
    fun <T> createVpcTeardownRetryConfig(): RetryConfig =
        RetryConfig
            .custom<T>()
            .maxAttempts(Constants.Retry.MAX_VPC_TEARDOWN_RETRIES)
            .intervalFunction { attemptCount ->
                // Exponential backoff: 5s, 10s, 20s, 40s
                Constants.Retry.VPC_TEARDOWN_BACKOFF_BASE_MS * (1L shl (attemptCount - 1))
            }.retryOnException { throwable ->
                when {
                    throwable !is Ec2Exception -> false
                    throwable.awsErrorDetails()?.errorCode() == "DependencyViolation" -> {
                        log.warn {
                            "DependencyViolation during VPC teardown - will retry: ${throwable.message}"
                        }
                        true
                    }
                    throwable.statusCode() in
                        Constants.HttpStatus.SERVER_ERROR_MIN..Constants.HttpStatus.SERVER_ERROR_MAX -> {
                        log.warn {
                            "AWS service error ${throwable.statusCode()} during VPC teardown - will retry"
                        }
                        true
                    }
                    else -> false
                }
            }.build()

    /**
     * Creates retry configuration for applying an S3 bucket policy whose principals are
     * IAM roles that were just created.
     *
     * IAM is eventually consistent, so a freshly created role may not yet be visible to S3's
     * policy validator. S3 rejects the policy with a 400 `MalformedPolicy` ("Invalid principal
     * in policy") until the role propagates. Retrying with backoff lets propagation catch up.
     *
     * - 5 attempts to cover propagation delay
     * - Retries on `MalformedPolicy` / "Invalid principal" S3 errors and on 5xx server errors
     * - Does NOT retry on 403 (forbidden) — that is a real permission error
     *
     * Exponential backoff: 1s, 2s, 4s, 8s, 16s
     *
     * @return RetryConfig configured for S3 bucket policy application
     */
    fun <T> createS3BucketPolicyRetryConfig(): RetryConfig =
        RetryConfig
            .custom<T>()
            .maxAttempts(Constants.Retry.MAX_INSTANCE_PROFILE_RETRIES)
            .intervalFunction { attemptCount ->
                // Exponential backoff: 1s, 2s, 4s, 8s, 16s
                Constants.Retry.EXPONENTIAL_BACKOFF_BASE_MS * (1L shl (attemptCount - 1))
            }.retryOnException { throwable ->
                when {
                    throwable !is S3Exception -> false
                    throwable.statusCode() == Constants.HttpStatus.FORBIDDEN -> {
                        log.warn { "Permission denied applying S3 bucket policy - will not retry" }
                        false
                    }
                    throwable.awsErrorDetails()?.errorCode() == "MalformedPolicy" ||
                        throwable.message?.contains("Invalid principal") == true -> {
                        log.warn { "IAM role not yet visible to S3 (eventual consistency) - will retry bucket policy" }
                        true
                    }
                    throwable.statusCode() in
                        Constants.HttpStatus.SERVER_ERROR_MIN..Constants.HttpStatus.SERVER_ERROR_MAX -> {
                        log.warn { "S3 server error ${throwable.statusCode()} applying bucket policy - will retry" }
                        true
                    }
                    else -> false
                }
            }.build()
}
