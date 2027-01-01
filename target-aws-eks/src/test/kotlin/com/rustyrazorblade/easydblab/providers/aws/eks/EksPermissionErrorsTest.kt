package com.rustyrazorblade.easydblab.providers.aws.eks

import com.rustyrazorblade.easydblab.events.Event
import com.rustyrazorblade.easydblab.events.EventBus
import com.rustyrazorblade.easydblab.events.RecordingEventListener
import com.rustyrazorblade.easydblab.kernel.CommandFailedException
import com.rustyrazorblade.easydblab.kernel.ProviderErrorKind
import com.rustyrazorblade.easydblab.providers.aws.AWSPolicy
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.catchThrowable
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import software.amazon.awssdk.awscore.exception.AwsErrorDetails
import software.amazon.awssdk.awscore.exception.AwsServiceException

/**
 * Which failures during an EKS `up` or `down` [EksPermissionErrors] reports as a refused call, and
 * which policy it tells the user to attach: `EasyDBLabEKS` for a refused EKS call, the EKS target's
 * policies for a refused call to another service. Any other failure passes through unreported.
 */
class EksPermissionErrorsTest {
    private val eventBus = EventBus()
    private val events = RecordingEventListener().also(eventBus::addListener)
    private val permissions = EksPermissionErrors(eventBus)

    companion object {
        private val ALL_POLICIES = AWSPolicy.UserIAM.EKS_SETUP_NAMES.joinToString(", ")
        private val EKS_REMEDY = "Attach the ${AWSPolicy.UserIAM.EKS_POLICY} policy"
        private const val OTHER_REMEDY = "Attach the EKS target's policies"

        private fun aws(
            service: String?,
            code: String?,
            status: Int,
        ): AwsServiceException {
            val details =
                AwsErrorDetails
                    .builder()
                    .serviceName(service)
                    .errorCode(code)
                    .errorMessage("refused by the test")
                    .build()
            return AwsServiceException
                .builder()
                .awsErrorDetails(details)
                .statusCode(status)
                .message("refused by the test")
                .build() as AwsServiceException
        }

        /** The failure an AWS call throws, the remedy it reports (null: not reported). */
        @JvmStatic
        fun failures(): List<Arguments> =
            listOf(
                Arguments.of("an EKS call denied", aws("eks", "AccessDeniedException", 403), EKS_REMEDY),
                Arguments.of("an EKS call denied, named in capitals", aws("EKS", "AccessDeniedException", 403), EKS_REMEDY),
                Arguments.of("an EC2 call unauthorized", aws("EC2", "UnauthorizedOperation", 403), OTHER_REMEDY),
                Arguments.of("a bare 403 from IAM", aws("Iam", null, 403), OTHER_REMEDY),
                Arguments.of("a 403 that names no service", aws(null, null, 403), OTHER_REMEDY),
                Arguments.of("a missing EKS resource", aws("eks", "ResourceNotFoundException", 404), null),
                Arguments.of("a skewed clock", aws("eks", "RequestTimeTooSkewed", 403), null),
            )
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("failures")
    fun `a refused AWS call fails naming the policy to attach, and any other failure passes through`(
        case: String,
        failure: AwsServiceException,
        remedy: String?,
    ) {
        val thrown = catchThrowable { permissions.mapped<Unit> { throw failure } }

        val reported = events.events.filterIsInstance<Event.Command.ProviderError>()
        if (remedy == null) {
            assertThat(thrown).describedAs(case).isSameAs(failure)
            assertThat(reported).describedAs(case).isEmpty()
        } else {
            assertThat(thrown).describedAs(case).isInstanceOf(CommandFailedException::class.java).hasCause(failure)
            assertThat(reported).describedAs(case).singleElement().satisfies({ event ->
                assertThat(event.kind).isEqualTo(ProviderErrorKind.PERMISSION_DENIED)
                assertThat(event.remedy).startsWith(remedy).contains(ALL_POLICIES)
            })
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("failures")
    fun `a refused call is found among the causes of a wrapped failure`(
        case: String,
        failure: AwsServiceException,
        remedy: String?,
    ) {
        val wrapped = IllegalStateException("the up step failed", failure)

        assertThat(permissions.reportDenied(wrapped)).describedAs(case).isEqualTo(remedy != null)
        assertThat(permissions.reportDenied(IllegalStateException("no AWS answer at all"))).isFalse()
    }
}
