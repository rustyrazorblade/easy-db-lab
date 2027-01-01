package com.rustyrazorblade.easydblab.services.aws.eks

import org.mockito.Mockito
import org.mockito.invocation.InvocationOnMock
import org.mockito.stubbing.Answer
import software.amazon.awssdk.core.SdkRequest
import software.amazon.awssdk.core.SdkResponse

/**
 * One AWS call as IAM authorizes it: the action, the resource ARN, and the condition keys with
 * their values.
 */
data class AwsCall(
    val action: String,
    val resource: String,
    val context: Map<String, List<String>> = emptyMap(),
)

/** The [AwsCall]s the in-memory SDK clients saw, in order. */
class AwsCallLog {
    private val recorded = mutableListOf<AwsCall>()

    val calls: List<AwsCall> get() = recorded.toList()

    fun add(call: AwsCall) {
        recorded += call
    }

    fun clear() = recorded.clear()
}

/** The condition keys `aws:ResourceTag/<key>` for [tags]. */
fun resourceTags(tags: Map<String, String>): Map<String, List<String>> =
    tags.entries.associate {
        "aws:ResourceTag/${it.key}" to
            listOf(it.value)
    }

/** The condition keys `aws:RequestTag/<key>` for [tags]. */
fun requestTags(tags: Map<String, String>): Map<String, List<String>> =
    tags.entries.associate {
        "aws:RequestTag/${it.key}" to
            listOf(it.value)
    }

/**
 * An SDK client of [type] whose request methods [answer] serves by method name.
 *
 * The SDK's convenience overloads (no argument, a builder consumer, a paginator) are the
 * interface's default methods, which end in the request method, so they reach [answer] too; only
 * a method that returns a response is served by [answer]. A request method [answer] returns null
 * for runs the SDK default, which throws
 * `UnsupportedOperationException`: a call no test scripted fails loudly.
 *
 * The client is built by Mockito's mock maker with [answer] as its only answer, not by
 * `java.lang.reflect.Proxy`: a JDK proxy of `Ec2Client` has more methods than one class
 * initializer can hold (`MethodTooLargeException`).
 */
fun <T : Any> sdkClient(
    type: Class<T>,
    answer: (request: SdkRequest) -> Any?,
): T = Mockito.mock(type, SdkAnswer(type.simpleName, answer))

/** Serves an in-memory SDK client's calls: requests through `answer`, defaults as the SDK has them. */
private class SdkAnswer(
    private val client: String,
    private val answer: (request: SdkRequest) -> Any?,
) : Answer<Any?> {
    override fun answer(invocation: InvocationOnMock): Any? {
        val method = invocation.method
        // A paginator takes a request too, but returns an iterable whose default calls the request method.
        val request =
            (invocation.arguments.singleOrNull() as? SdkRequest)?.takeIf {
                SdkResponse::class.java.isAssignableFrom(
                    method.returnType,
                )
            }
        return when {
            method.name == "close" -> null
            method.name == "serviceName" -> client
            method.name == "toString" -> "in-memory SDK client"
            request != null -> answer(request) ?: invocation.callRealMethod()
            method.isDefault -> invocation.callRealMethod()
            else -> throw UnsupportedOperationException("$client.${method.name}")
        }
    }
}
