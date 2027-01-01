package com.rustyrazorblade.easydblab.services.aws.eks

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Decides whether a set of identity policies lets one [AwsCall] through, the way IAM does for a
 * caller with no permission boundary or SCP: a matching `Deny` refuses it; otherwise one matching
 * `Allow` must hold, where a statement matches when its action and resource patterns match the
 * call and every one of its conditions holds.
 *
 * It knows only what the easy-db-lab policies use, so it never allows by default: `StringEquals`
 * and `StringLike` with any number of values, and a missing key as not holding. A statement that
 * matches a call and uses `NotAction`, `NotResource` or any other condition operator fails the
 * check with [UnsupportedPolicyException].
 */
class IamPolicyEvaluator(
    documents: List<String>,
) {
    /** A policy statement this evaluator cannot decide on. */
    class UnsupportedPolicyException(
        message: String,
    ) : RuntimeException(message)

    private class Condition(
        val operator: String,
        val key: String,
        val values: List<String>,
    )

    private class Statement(
        val sid: String,
        val allow: Boolean,
        val actions: List<String>,
        val resources: List<String>,
        val conditions: List<Condition>,
        val unsupported: String?,
    )

    private val statements = documents.flatMap(::parse)

    /** True when the policies allow [call]. */
    fun allows(call: AwsCall): Boolean {
        val matching = statements.filter { it.appliesTo(call) && it.holds(call) }
        return matching.none { !it.allow } && matching.any { it.allow }
    }

    /** The statement ids that allow [call], for a failure message. */
    fun allowedBy(call: AwsCall): List<String> = statements.filter { it.allow && it.appliesTo(call) && it.holds(call) }.map { it.sid }

    private fun Statement.appliesTo(call: AwsCall): Boolean =
        actions.any { glob(it, ignoreCase = true).matches(call.action) } && resources.any { glob(it).matches(call.resource) }

    private fun Statement.holds(call: AwsCall): Boolean {
        unsupported?.let { throw UnsupportedPolicyException("Statement $sid uses $it, which the evaluator does not decide on") }
        return conditions.all { it.holds(call.context) }
    }

    private fun Condition.holds(context: Map<String, List<String>>): Boolean {
        val present = context.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value ?: return false
        return when (operator) {
            "StringEquals" -> present.any { it in values }
            "StringLike" -> present.any { value -> values.any { glob(it).matches(value) } }
            else -> throw UnsupportedPolicyException("The condition operator $operator is not supported")
        }
    }

    private fun parse(document: String): List<Statement> {
        val root = Json.parseToJsonElement(document).jsonObject
        val raw = root.getValue("Statement")
        val list = if (raw is JsonArray) raw.map { it.jsonObject } else listOf(raw.jsonObject)
        return list.map(::statement)
    }

    private fun statement(json: JsonObject): Statement {
        val unsupported = listOf("NotAction", "NotResource", "NotPrincipal").firstOrNull { it in json }
        return Statement(
            sid = json["Sid"]?.jsonPrimitive?.content ?: "(no Sid)",
            allow = json.getValue("Effect").jsonPrimitive.content == "Allow",
            actions = strings(json["Action"]),
            resources = strings(json["Resource"]),
            conditions =
                json["Condition"]
                    ?.jsonObject
                    ?.flatMap { (operator, keys) ->
                        keys.jsonObject.map { (key, values) -> Condition(operator, key, strings(values)) }
                    }.orEmpty(),
            unsupported = unsupported,
        )
    }

    private fun strings(element: JsonElement?): List<String> =
        when (element) {
            null -> emptyList()
            is JsonArray -> element.map { it.jsonPrimitive.content }
            else -> listOf(element.jsonPrimitive.content)
        }

    /** An IAM wildcard pattern: `*` is any run of characters and `?` is one character. */
    private fun glob(
        pattern: String,
        ignoreCase: Boolean = false,
    ): Regex {
        val regex =
            pattern.split('*').joinToString(".*") { part ->
                part.split('?').joinToString(".") { Regex.escape(it) }
            }
        return if (ignoreCase) Regex(regex, RegexOption.IGNORE_CASE) else Regex(regex)
    }
}
