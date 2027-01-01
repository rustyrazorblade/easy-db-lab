package com.rustyrazorblade.easydblab.providers.aws.eks

import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.toEvent
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.kernel.ProviderErrorHandler
import com.rustyrazorblade.easydblab.kernel.ProviderErrorKind
import com.rustyrazorblade.easydblab.kernel.causeChain
import com.rustyrazorblade.easydblab.providers.aws.AWSPolicy
import com.rustyrazorblade.easydblab.providers.aws.AwsErrorHandler
import software.amazon.awssdk.awscore.exception.AwsServiceException

/**
 * Turns an AWS access-denied answer during an EKS `up` or `down` into a failure that names the
 * policy to attach.
 *
 * The shared AWS handler names the VM target's policies, which an EKS user does not need. An EKS
 * call that is refused needs `EasyDBLabEKS`; an EC2 or IAM call needs one of the policies the EKS
 * profile's setup prints. The answer is reported once, as a provider error event, and the command
 * fails without a second report.
 */
class EksPermissionErrors(
    private val eventBus: EventBus,
    private val handler: ProviderErrorHandler = AwsErrorHandler(),
) {
    private companion object {
        const val EKS_SERVICE = "eks"
    }

    /** Runs [call]; an access-denied AWS answer fails with the policy to attach. */
    fun <T> mapped(call: () -> T): T =
        try {
            call()
        } catch (e: AwsServiceException) {
            if (reportDenied(e)) throw CommandFailedException("AWS refused an EKS target call: ${e.message}", e)
            throw e
        }

    /**
     * Reports [failure] with the policy to attach when an AWS access-denied answer is among its
     * causes; returns whether it was one.
     */
    fun reportDenied(failure: Throwable): Boolean {
        val aws = failure.causeChain().filterIsInstance<AwsServiceException>().firstOrNull() ?: return false
        val description = handler.describe(aws)
        if (description?.kind != ProviderErrorKind.PERMISSION_DENIED) return false
        eventBus.emit(description.copy(remedy = remedyFor(aws)).toEvent())
        return true
    }

    private fun remedyFor(error: AwsServiceException): String {
        val service = error.awsErrorDetails()?.serviceName().orEmpty()
        val policies = AWSPolicy.UserIAM.EKS_SETUP_NAMES.joinToString(", ")
        return if (service.equals(EKS_SERVICE, ignoreCase = true)) {
            "Attach the ${AWSPolicy.UserIAM.EKS_POLICY} policy to this AWS identity " +
                "(the EKS target needs $policies; 'easy-db-lab profile setup' prints them)."
        } else {
            "Attach the EKS target's policies to this AWS identity: $policies " +
                "('easy-db-lab profile setup' prints them)."
        }
    }
}
