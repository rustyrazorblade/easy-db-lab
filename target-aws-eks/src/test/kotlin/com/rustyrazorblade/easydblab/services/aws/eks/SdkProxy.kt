package com.rustyrazorblade.easydblab.services.aws.eks

import software.amazon.awssdk.core.SdkRequest
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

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

private val invokeDefault: (Any, Method, Array<Any?>) -> Any? = InvocationHandler::invokeDefault

/**
 * An SDK client of [type] whose request methods [answer] serves by method name.
 *
 * The SDK's convenience overloads (no argument, a builder consumer, a paginator) are the
 * interface's default methods, which end in the request method, so they reach [answer] too. A
 * request method [answer] returns null for runs the SDK default, which throws
 * `UnsupportedOperationException`: a call no test scripted fails loudly.
 */
fun <T : Any> sdkClient(
    type: Class<T>,
    answer: (request: SdkRequest) -> Any?,
): T {
    val handler =
        InvocationHandler { proxy, method, args ->
            val arguments: Array<Any?> = args ?: emptyArray()
            val request = arguments.singleOrNull() as? SdkRequest
            when {
                method.name == "close" -> null
                method.name == "serviceName" -> type.simpleName
                method.declaringClass == Any::class.java -> objectMethod(proxy, method, arguments)
                request != null -> answer(request) ?: callDefault(proxy, method, arguments)
                method.isDefault -> callDefault(proxy, method, arguments)
                else -> throw UnsupportedOperationException("${type.simpleName}.${method.name}")
            }
        }
    return type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type), handler))
}

private fun callDefault(
    proxy: Any,
    method: Method,
    arguments: Array<Any?>,
): Any? =
    try {
        invokeDefault(proxy, method, arguments)
    } catch (e: InvocationTargetException) {
        throw e.targetException
    }

private fun objectMethod(
    proxy: Any,
    method: Method,
    arguments: Array<Any?>,
): Any =
    when (method.name) {
        "equals" -> proxy === arguments.firstOrNull()
        "hashCode" -> System.identityHashCode(proxy)
        else -> "in-memory SDK client"
    }
